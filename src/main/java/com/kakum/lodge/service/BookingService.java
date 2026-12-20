package com.kakum.lodge.service;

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
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The booking rules: dates, capacity, overlap, pricing, history and retry-safe creation.
 * <p>
 * Reads are lock-free: bookings are immutable and the repository is a concurrent map.
 * Every write runs inside {@link BookingLocks}, which holds the lock of each cabin it touches, so the
 * availability check and the write it guards cannot interleave with another write to that cabin.
 */
@Service
public class BookingService {

    private final BookingRepository bookings;
    private final CabinRepository cabins;
    private final BookingPriceCalculator priceCalculator;
    private final BookingLocks locks;
    private final IdempotencyRegistry idempotency;
    private final BookingHistoryRepository history;
    private final Clock clock;

    public BookingService(BookingRepository bookings, CabinRepository cabins,
                          BookingPriceCalculator priceCalculator, BookingLocks locks,
                          IdempotencyRegistry idempotency, BookingHistoryRepository history, Clock clock) {
        this.bookings = bookings;
        this.cabins = cabins;
        this.priceCalculator = priceCalculator;
        this.locks = locks;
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
        return locks.forNewBooking(r.cabinId(), () -> {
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
        return locks.forExistingBooking(id, r.cabinId(), current -> {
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
        locks.forExistingBooking(id, null, current -> {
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
     * Checks that need no lock and keep the original error precedence: unknown cabin (404), then dates (400).
     * Runs before any lock is taken, so an over-long stay never reaches pricing.
     */
    private void checkRequest(BookingRequest r) {
        if (!cabins.existsById(r.cabinId())) {
            throw new NotFoundException("Cabin " + r.cabinId() + " not found");
        }
        StayDates.check(r.checkIn(), r.checkOut());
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

    /**
     * History is readable by any caller (there is no authentication) and keeps every past version of a booking,
     * including cancelled ones, so its snapshots show the phone number masked to its last 4 digits. The full
     * number of an active booking is still available from {@code GET /api/bookings/{id}}.
     */
    static BookingEventResponse toEventResponse(BookingEvent e) {
        return new BookingEventResponse(e.eventId(), e.bookingId(), e.type(), e.occurredAt(),
                e.before() == null ? null : toHistorySnapshot(e.before()),
                e.after() == null ? null : toHistorySnapshot(e.after()));
    }

    private static BookingResponse toHistorySnapshot(Booking b) {
        BookingResponse full = toResponse(b);
        return new BookingResponse(full.id(), full.cabinId(), full.checkIn(), full.checkOut(), full.guests(),
                full.guestName(), maskPhone(full.phone()), full.nights(), full.totalPrice());
    }

    /** Keeps the last 4 characters, e.g. {@code 0241234567} → {@code ******4567}; shorter values are fully masked. */
    static String maskPhone(String phone) {
        int visible = phone.length() > 4 ? 4 : 0;
        return "*".repeat(phone.length() - visible) + phone.substring(phone.length() - visible);
    }

    static BookingResponse toResponse(Booking b) {
        return new BookingResponse(b.getId(), b.getCabinId(), b.getCheckIn(), b.getCheckOut(),
                b.getGuests(), b.getGuestName(), b.getPhone(),
                BookingPriceCalculator.nights(b.getCheckIn(), b.getCheckOut()), b.getTotalPrice());
    }
}
