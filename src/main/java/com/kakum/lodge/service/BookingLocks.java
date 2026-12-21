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
 * Locks the rows a booking write needs, so {@link BookingService} only states the rules. A new booking locks its
 * cabin; a change first locks the booking, then its current and target cabins. Cabins are always locked in
 * ascending id order and a booking row never after a cabin row, which prevents deadlocks. Locks last until the
 * caller's transaction ends, hence {@link Propagation#MANDATORY}.
 */
@Component
public class BookingLocks {

    private final BookingRepository bookings;
    private final CabinRepository cabins;

    public BookingLocks(BookingRepository bookings, CabinRepository cabins) {
        this.bookings = bookings;
        this.cabins = cabins;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public <T> T forNewBooking(Long cabinId, Supplier<T> write) {
        cabins.lockById(cabinId);
        return write.get();
    }

    /** @throws NotFoundException if the booking does not exist or was cancelled while this request waited */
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
