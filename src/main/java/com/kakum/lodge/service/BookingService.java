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
 * The booking rules. Each write is one transaction: it locks its rows through {@link BookingLocks}, then checks,
 * writes and records history, so a change and its history are committed together or not at all.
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

    /** Works for cancelled bookings; a seeded booking that never changed has an empty history. */
    public List<BookingEventResponse> history(Long id) {
        List<BookingEvent> events = history.findByBookingId(id);
        if (events.isEmpty() && bookings.findById(id).isEmpty()) {
            throw new NotFoundException("Booking " + id + " not found");
        }
        return events.stream().map(BookingMapper::toEventResponse).toList();
    }

    /** With an {@code idempotencyKey}, a repeat of an earlier successful request replays its response. */
    @Transactional
    public BookingCreation create(BookingRequest request, String idempotencyKey) {
        if (idempotencyKey == null) {
            return new BookingCreation(create(request), false);
        }
        return idempotency.createOnce(idempotencyKey, request, () -> create(request));
    }

    @Transactional
    public BookingResponse create(BookingRequest request) {
        checkRequest(request);
        return locks.forNewBooking(request.cabinId(), () -> {
            Cabin cabin = findCabin(request.cabinId());   // it may have been deleted while we waited for the lock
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
        find(id);   // an unknown booking is reported before any problem with the request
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

    @Transactional
    public void delete(Long id) {
        locks.forExistingBooking(id, null, current -> {
            bookings.deleteById(id);
            record(id, BookingEventType.CANCELLED, current, null);
            return Boolean.TRUE;
        });
    }

    /** Same transaction as the write: if recording fails, the write is rolled back too. */
    private void record(Long bookingId, BookingEventType type, Booking before, Booking after) {
        history.append(bookingId, type, clock.instant(), before, after);
    }

    /** Unknown cabin (404) before bad dates (400), checked before any lock is taken. */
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

    /** The message names dates only, never the other guest. Caller must hold the cabin's lock. */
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

    /** The agreed price stays unless the cabin or dates change. */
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
