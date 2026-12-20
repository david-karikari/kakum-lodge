package com.kakum.lodge.service;

import com.kakum.lodge.concurrency.CabinLockRegistry;
import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingEventResponse;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.model.BookingEventType;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingHistoryRepository;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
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

    /**
     * Longest stay accepted, in nights. Pricing walks the stay night by night under the cabin lock, so an
     * unbounded stay (or a typo such as 2207 for 2027) could hold the lock for minutes and block the cabin.
     */
    public static final int MAX_NIGHTS = 365;

    private final BookingRepository bookings;
    private final CabinRepository cabins;
    private final BookingPriceCalculator priceCalculator;
    private final CabinLockRegistry cabinLocks;
    private final IdempotencyRegistry idempotency;
    private final BookingHistoryRepository history;
    private final Clock clock;

    public BookingService(BookingRepository bookings, CabinRepository cabins,
                          BookingPriceCalculator priceCalculator, CabinLockRegistry cabinLocks,
                          IdempotencyRegistry idempotency, BookingHistoryRepository history, Clock clock) {
        this.bookings = bookings;
        this.cabins = cabins;
        this.priceCalculator = priceCalculator;
        this.cabinLocks = cabinLocks;
        this.idempotency = idempotency;
        this.history = history;
        this.clock = clock;
    }

    public List<BookingResponse> list(Long cabinId) {
        List<Booking> found = cabinId == null ? bookings.findAll() : bookings.findByCabinId(cabinId);
        return found.stream().map(BookingService::toResponse).toList();
    }

    public BookingResponse get(Long id) { return toResponse(find(id)); }

    /**
     * The booking's history, oldest first. Works for cancelled bookings too. A booking that exists but has
     * never changed since start-up (the seeded ones) has an empty history; an id never seen is a 404.
     */
    public List<BookingEventResponse> history(Long id) {
        List<BookingEvent> events = history.findByBookingId(id);
        if (events.isEmpty() && bookings.findById(id).isEmpty()) {
            throw new NotFoundException("Booking " + id + " not found");
        }
        return events.stream().map(BookingService::toEventResponse).toList();
    }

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
            recordOrUndo(saved.getId(), BookingEventType.CREATED, null, saved,
                    () -> bookings.deleteById(saved.getId()));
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
            recordOrUndo(id, BookingEventType.UPDATED, current, saved, () -> bookings.save(current));
            return toResponse(saved);
        });
    }

    /** Cancels the booking: it leaves the active bookings, freeing its nights. */
    public void delete(Long id) {
        underBookingLocks(id, null, current -> {
            // History first: if recording fails, the booking has not been removed.
            history.append(id, BookingEventType.CANCELLED, clock.instant(), current, null);
            bookings.deleteById(id);
            return Boolean.TRUE;
        });
    }

    /**
     * Appends the history event for a write that has just been applied. If the append fails, the write is
     * reverted with {@code undo} and the failure propagates, so the caller never reports success without
     * history. This is a best-effort compensation under the cabin lock, not a database transaction.
     */
    private void recordOrUndo(Long bookingId, BookingEventType type, Booking before, Booking after, Runnable undo) {
        try {
            history.append(bookingId, type, clock.instant(), before, after);
        } catch (RuntimeException e) {
            try {
                undo.run();
            } catch (RuntimeException undoFailure) {
                e.addSuppressed(undoFailure);   // keep the original cause; the undo failure travels with it
            }
            throw e;
        }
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

    /**
     * Checks that need no lock and keep the original error precedence: unknown cabin (404), then dates (400).
     * Runs before any lock is taken, so an over-long stay never reaches pricing.
     */
    private void checkRequest(BookingRequest r) {
        if (!cabins.existsById(r.cabinId())) {
            throw new NotFoundException("Cabin " + r.cabinId() + " not found");
        }
        checkStayDates(r.checkIn(), r.checkOut());
    }

    /** The stay rules shared by bookings and availability searches: check-out after check-in, at most MAX_NIGHTS. */
    static void checkStayDates(LocalDate checkIn, LocalDate checkOut) {
        if (!checkOut.isAfter(checkIn)) {
            throw new BadRequestException("Check-out must be after check-in");
        }
        if (ChronoUnit.DAYS.between(checkIn, checkOut) > MAX_NIGHTS) {
            throw new BadRequestException("Stay is too long",
                    Map.of("checkOut", "must be at most " + MAX_NIGHTS + " nights after check-in"));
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

    static BookingEventResponse toEventResponse(BookingEvent e) {
        return new BookingEventResponse(e.eventId(), e.bookingId(), e.type(), e.occurredAt(),
                e.before() == null ? null : toResponse(e.before()),
                e.after() == null ? null : toResponse(e.after()));
    }

    static BookingResponse toResponse(Booking b) {
        return new BookingResponse(b.getId(), b.getCabinId(), b.getCheckIn(), b.getCheckOut(),
                b.getGuests(), b.getGuestName(), b.getPhone(),
                BookingPriceCalculator.nights(b.getCheckIn(), b.getCheckOut()), b.getTotalPrice());
    }
}
