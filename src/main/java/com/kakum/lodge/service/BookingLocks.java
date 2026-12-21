package com.kakum.lodge.service;

import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Decides which database rows a booking write must lock and locks them, so that {@link BookingService} only
 * states the booking rules. The locks are PostgreSQL row locks ({@code SELECT … FOR UPDATE}), held until the
 * caller's transaction commits or rolls back, so they also coordinate several application instances.
 * <ul>
 *   <li>A new booking locks its cabin's row.</li>
 *   <li>A change to an existing booking first locks the booking's row, so it cannot be moved or cancelled by
 *       anyone else, then the rows of the cabin it is in and, if it moves, of the target cabin.</li>
 * </ul>
 * Deadlock avoidance: cabin rows are always locked in ascending id order, and a booking row is only ever locked
 * before cabin rows, never while holding one. If PostgreSQL still reports a deadlock or lock failure, the request
 * is answered with {@code 409} and can be retried.
 * <p>
 * Every method requires an active transaction ({@link Propagation#MANDATORY}): without one, the locks would be
 * released as soon as they were taken.
 */
@Component
public class BookingLocks {

    private final BookingRepository bookings;
    private final CabinRepository cabins;

    public BookingLocks(BookingRepository bookings, CabinRepository cabins) {
        this.bookings = bookings;
        this.cabins = cabins;
    }

    /** Locks the cabin a new booking is for, then runs {@code write}. A cabin deleted meanwhile is a 404 in {@code write}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public <T> T forNewBooking(Long cabinId, Supplier<T> write) {
        cabins.lockById(cabinId);
        return write.get();
    }

    /**
     * Locks the booking, then its current cabin and, when {@code targetCabinId} is not {@code null}, the target
     * cabin, and runs {@code write} with the booking as it is under those locks.
     *
     * @throws NotFoundException if the booking does not exist, or was cancelled before its lock was granted
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public <T> T forExistingBooking(Long bookingId, Long targetCabinId, Function<Booking, T> write) {
        Booking current = bookings.lockById(bookingId)
                .orElseThrow(() -> new NotFoundException("Booking " + bookingId + " not found"));
        Stream.of(current.getCabinId(), targetCabinId)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .forEach(cabins::lockById);
        return write.apply(current);
    }
}
