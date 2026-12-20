package com.kakum.lodge.service;

import com.kakum.lodge.concurrency.CabinLockRegistry;
import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * Booking rules and their coordination.
 * <p>
 * Reads are lock-free: bookings are immutable and the repository is a concurrent map.
 * Every write runs under the lock of each cabin it touches ({@link CabinLockRegistry}), so the
 * availability check and the write it guards cannot interleave with another write to that cabin.
 */
@Service
public class BookingService {

    /** How often an update/cancel retries when the booking moved to another cabin while it waited for locks. */
    static final int MAX_LOCK_ATTEMPTS = 10;

    private final BookingRepository bookings;
    private final CabinRepository cabins;
    private final BookingPriceCalculator priceCalculator;
    private final CabinLockRegistry cabinLocks;
    private final IdempotencyRegistry idempotency;

    public BookingService(BookingRepository bookings, CabinRepository cabins,
                          BookingPriceCalculator priceCalculator, CabinLockRegistry cabinLocks,
                          IdempotencyRegistry idempotency) {
        this.bookings = bookings;
        this.cabins = cabins;
        this.priceCalculator = priceCalculator;
        this.cabinLocks = cabinLocks;
        this.idempotency = idempotency;
    }

    public List<BookingResponse> list(Long cabinId) {
        List<Booking> found = cabinId == null ? bookings.findAll() : bookings.findByCabinId(cabinId);
        return found.stream().map(BookingService::toResponse).toList();
    }

    public BookingResponse get(Long id) { return toResponse(find(id)); }

    /**
     * Creates a booking. With an {@code idempotencyKey} (the optional Idempotency-Key header), a repeat of an
     * earlier successful request replays its response instead of creating another booking.
     */
    public BookingCreation create(BookingRequest r, String idempotencyKey) {
        if (idempotencyKey == null) {
            return new BookingCreation(create(r), false);
        }
        return idempotency.createOnce(idempotencyKey, r, () -> create(r));
    }

    public BookingResponse create(BookingRequest r) {
        checkRequest(r);   // also guarantees we only ever lock cabins that exist
        return cabinLocks.withCabinLock(r.cabinId(), () -> {
            Cabin cabin = findCabin(r.cabinId());   // re-check: the cabin may have been deleted meanwhile
            checkCapacity(cabin, r.guests());
            ensureNoOverlap(r.cabinId(), r.checkIn(), r.checkOut(), null);
            BigDecimal totalPrice = priceCalculator.totalFor(cabin, r.checkIn(), r.checkOut());
            Booking saved = bookings.save(new Booking(null, r.cabinId(), r.checkIn(), r.checkOut(),
                    r.guests(), r.guestName(), r.phone(), totalPrice));
            return toResponse(saved);
        });
    }

    public BookingResponse update(Long id, BookingRequest r) {
        find(id);          // unknown booking is reported before anything about the request (existing behaviour)
        checkRequest(r);
        return underBookingLocks(id, r.cabinId(), current -> {
            Cabin cabin = findCabin(r.cabinId());
            checkCapacity(cabin, r.guests());
            ensureNoOverlap(r.cabinId(), r.checkIn(), r.checkOut(), id);
            Booking saved = bookings.save(new Booking(id, r.cabinId(), r.checkIn(), r.checkOut(),
                    r.guests(), r.guestName(), r.phone(), priceForUpdate(current, cabin, r)));
            return toResponse(saved);
        });
    }

    /** Cancels the booking: it leaves the active bookings, freeing its nights. */
    public void delete(Long id) {
        underBookingLocks(id, null, current -> {
            bookings.deleteById(id);
            return Boolean.TRUE;
        });
    }

    /**
     * Read-lock-recheck-retry: read the booking's cabin without a lock, lock that cabin (and the target
     * cabin, if any), then re-read. If the booking moved to another cabin in between, the locks held are
     * the wrong ones, so release them and try again. {@code action} runs with the correct locks held and
     * receives the booking as it is under those locks; it must not return {@code null}.
     */
    private <T> T underBookingLocks(Long bookingId, Long targetCabinId, Function<Booking, T> action) {
        for (int attempt = 1; attempt <= MAX_LOCK_ATTEMPTS; attempt++) {
            Long currentCabinId = find(bookingId).getCabinId();
            List<Long> cabinIds = targetCabinId == null ? List.of(currentCabinId) : List.of(currentCabinId, targetCabinId);
            Optional<T> result = cabinLocks.withCabinLocks(cabinIds, () -> {
                Booking locked = find(bookingId);   // 404 if it was cancelled while we waited
                if (!locked.getCabinId().equals(currentCabinId)) {
                    return Optional.empty();        // moved: wrong locks, retry
                }
                return Optional.of(action.apply(locked));
            });
            if (result.isPresent()) {
                return result.get();
            }
        }
        throw new ConflictException("Booking " + bookingId + " is being changed by another request; please retry");
    }

    /** Checks that need no lock and keep the original error precedence: unknown cabin (404), then dates (400). */
    private void checkRequest(BookingRequest r) {
        if (!cabins.existsById(r.cabinId())) {
            throw new NotFoundException("Cabin " + r.cabinId() + " not found");
        }
        if (!r.checkOut().isAfter(r.checkIn())) {
            throw new BadRequestException("Check-out must be after check-in");
        }
    }

    private void checkCapacity(Cabin cabin, int guests) {
        if (guests > cabin.getSleeps()) {
            throw new BadRequestException("Too many guests for cabin " + cabin.getId(),
                    Map.of("guests", "must not exceed the cabin's capacity of " + cabin.getSleeps()));
        }
    }

    /**
     * Rejects the stay if it shares a night with another active booking of the same cabin.
     * {@code excludedBookingId} lets an update ignore the booking being updated.
     * The message names dates only, never the other guest's details. Caller must hold the cabin's lock.
     */
    private void ensureNoOverlap(Long cabinId, LocalDate checkIn, LocalDate checkOut, Long excludedBookingId) {
        bookings.findByCabinId(cabinId).stream()
                .filter(existing -> !Objects.equals(existing.getId(), excludedBookingId))
                .filter(existing -> existing.overlaps(checkIn, checkOut))
                .findFirst()
                .ifPresent(existing -> {
                    throw new ConflictException("Cabin " + cabinId + " is already booked from "
                            + existing.getCheckIn() + " to " + existing.getCheckOut());
                });
    }

    /** Keeps the agreed price unless the stay itself (cabin or dates) changes; then prices at today's rate. */
    private BigDecimal priceForUpdate(Booking current, Cabin targetCabin, BookingRequest r) {
        return current.isSameStay(r.cabinId(), r.checkIn(), r.checkOut())
                ? current.getTotalPrice()
                : priceCalculator.totalFor(targetCabin, r.checkIn(), r.checkOut());
    }

    private Booking find(Long id) {
        return bookings.findById(id).orElseThrow(() -> new NotFoundException("Booking " + id + " not found"));
    }

    private Cabin findCabin(Long cabinId) {
        return cabins.findById(cabinId).orElseThrow(() -> new NotFoundException("Cabin " + cabinId + " not found"));
    }

    static BookingResponse toResponse(Booking b) {
        return new BookingResponse(b.getId(), b.getCabinId(), b.getCheckIn(), b.getCheckOut(),
                b.getGuests(), b.getGuestName(), b.getPhone(),
                BookingPriceCalculator.nights(b.getCheckIn(), b.getCheckOut()), b.getTotalPrice());
    }
}
