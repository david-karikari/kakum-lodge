package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingEventResponse;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.mapper.BookingMapper;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.model.BookingEventType;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingHistoryRepository;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The booking rules: dates, capacity, overlap, pricing, history and retry-safe creation.
 * <p>
 * Reads take no locks. Every write is one database transaction: {@link BookingLocks} first locks the rows of
 * the booking and each cabin it touches, so the availability check and the write it guards cannot interleave
 * with another write to that cabin, on this or any other instance. The history event is written in the same
 * transaction, so a change and its history are committed together or not at all. The database's exclusion
 * constraint backs up the overlap check.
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
        return found.stream().map(BookingMapper::toResponse).toList();
    }

    public BookingResponse get(Long id) { return BookingMapper.toResponse(find(id)); }

    /**
     * The booking's history, oldest first. Works for cancelled bookings too. A booking that exists but has
     * never changed since it was seeded has an empty history; an id never seen is a 404.
     */
    public List<BookingEventResponse> history(Long id) {
        List<BookingEvent> events = history.findByBookingId(id);
        if (events.isEmpty() && bookings.findById(id).isEmpty()) {
            throw new NotFoundException("Booking " + id + " not found");
        }
        return events.stream().map(BookingMapper::toEventResponse).toList();
    }

    /**
     * Creates a booking. With an {@code idempotencyKey} (the optional Idempotency-Key header), a repeat of an
     * earlier successful request replays its response instead of creating another booking.
     */
    @Transactional
    public BookingCreation create(BookingRequest request, String idempotencyKey) {
        if (idempotencyKey == null) {
            return new BookingCreation(create(request), false);
        }
        return idempotency.createOnce(idempotencyKey, request, () -> create(request));
    }

    @Transactional
    public BookingResponse create(BookingRequest request) {
        checkRequest(request);   // also guarantees we only ever lock cabins that exist
        return locks.forNewBooking(request.cabinId(), () -> {
            Cabin cabin = findCabin(request.cabinId());   // re-check: the cabin may have been deleted meanwhile
            checkCapacity(cabin, request.guests());
            ensureNoOverlap(request.cabinId(), request.checkIn(), request.checkOut(), null);
            BigDecimal totalPrice = priceCalculator.totalFor(cabin, request.checkIn(), request.checkOut());
            Booking saved = bookings.save(new Booking(null, request.cabinId(), request.checkIn(), request.checkOut(),
                    request.guests(), request.guestName(), request.phone(), totalPrice));
            record(saved.getId(), BookingEventType.CREATED, null, saved);
            return BookingMapper.toResponse(saved);
        });
    }

    @Transactional
    public BookingResponse update(Long id, BookingRequest request) {
        find(id);          // unknown booking is reported before anything about the request (existing behaviour)
        checkRequest(request);
        return locks.forExistingBooking(id, request.cabinId(), current -> {
            Cabin cabin = findCabin(request.cabinId());
            checkCapacity(cabin, request.guests());
            ensureNoOverlap(request.cabinId(), request.checkIn(), request.checkOut(), id);
            Booking saved = bookings.save(new Booking(id, request.cabinId(), request.checkIn(), request.checkOut(),
                    request.guests(), request.guestName(), request.phone(), priceForUpdate(current, cabin, request)));
            record(id, BookingEventType.UPDATED, current, saved);
            return BookingMapper.toResponse(saved);
        });
    }

    /** Cancels the booking: it leaves the active bookings, freeing its nights. */
    @Transactional
    public void delete(Long id) {
        locks.forExistingBooking(id, null, current -> {
            bookings.deleteById(id);
            record(id, BookingEventType.CANCELLED, current, null);
            return Boolean.TRUE;
        });
    }

    /**
     * Appends the history event for a write made in the same transaction. If the append fails, the exception
     * rolls the whole transaction back, so the write is never committed without its history.
     */
    private void record(Long bookingId, BookingEventType type, Booking before, Booking after) {
        history.append(bookingId, type, clock.instant(), before, after);
    }

    /**
     * Checks that need no lock and keep the original error precedence: unknown cabin (404), then dates (400).
     * Runs before any lock is taken, so an invalid request never waits for, or holds, a row lock.
     */
    private void checkRequest(BookingRequest request) {
        if (!cabins.existsById(request.cabinId())) {
            throw new NotFoundException("Cabin " + request.cabinId() + " not found");
        }
        StayDates.check(request.checkIn(), request.checkOut());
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
     * The message names dates only, never the other guest's details. Caller must hold the cabin's row lock.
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
    private BigDecimal priceForUpdate(Booking current, Cabin targetCabin, BookingRequest request) {
        return current.isSameStay(request.cabinId(), request.checkIn(), request.checkOut())
                ? current.getTotalPrice()
                : priceCalculator.totalFor(targetCabin, request.checkIn(), request.checkOut());
    }

    private Booking find(Long id) {
        return bookings.findById(id).orElseThrow(() -> new NotFoundException("Booking " + id + " not found"));
    }

    private Cabin findCabin(Long cabinId) {
        return cabins.findById(cabinId).orElseThrow(() -> new NotFoundException("Cabin " + cabinId + " not found"));
    }
}
