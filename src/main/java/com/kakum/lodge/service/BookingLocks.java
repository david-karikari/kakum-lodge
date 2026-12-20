package com.kakum.lodge.service;

import com.kakum.lodge.concurrency.CabinLockRegistry;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.repository.BookingRepository;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Decides which cabin locks a booking write needs and runs the write while holding them, so that
 * {@link BookingService} only states the booking rules.
 * <ul>
 *   <li>A new booking locks its cabin.</li>
 *   <li>A change to an existing booking locks the cabin it is in now (and the target cabin, if it moves).
 *       The booking's cabin is read without a lock, so it may move before the locks are held: the
 *       booking is re-read under the locks, and if it moved, the locks are released and the attempt
 *       repeated (read-lock-recheck-retry), up to {@link #MAX_LOCK_ATTEMPTS} times, then {@code 409}.</li>
 * </ul>
 * Lock ordering, which prevents deadlock when two cabins are locked, is handled by {@link CabinLockRegistry}.
 */
@Component
public class BookingLocks {

    /** How often a change retries when the booking moved to another cabin while it waited for locks. */
    public static final int MAX_LOCK_ATTEMPTS = 10;

    private final BookingRepository bookings;
    private final CabinLockRegistry cabinLocks;

    public BookingLocks(BookingRepository bookings, CabinLockRegistry cabinLocks) {
        this.bookings = bookings;
        this.cabinLocks = cabinLocks;
    }

    /** Runs {@code write} holding the lock of the cabin a new booking is for. The cabin must exist. */
    public <T> T forNewBooking(Long cabinId, Supplier<T> write) {
        return cabinLocks.withCabinLock(cabinId, write);
    }

    /**
     * Runs {@code write} holding the lock of the booking's current cabin and, when {@code targetCabinId} is
     * not {@code null}, of the target cabin too. {@code write} receives the booking as it is under those
     * locks and must not return {@code null}.
     *
     * @throws NotFoundException if the booking does not exist, or was cancelled while waiting
     * @throws ConflictException if the booking kept moving for {@link #MAX_LOCK_ATTEMPTS} attempts
     */
    public <T> T forExistingBooking(Long bookingId, Long targetCabinId, Function<Booking, T> write) {
        for (int attempt = 1; attempt <= MAX_LOCK_ATTEMPTS; attempt++) {
            Long currentCabinId = find(bookingId).getCabinId();
            List<Long> cabinIds = targetCabinId == null ? List.of(currentCabinId) : List.of(currentCabinId, targetCabinId);
            Optional<T> result = cabinLocks.withCabinLocks(cabinIds, () -> {
                Booking locked = find(bookingId);   // 404 if it was cancelled while we waited
                if (!locked.getCabinId().equals(currentCabinId)) {
                    return Optional.empty();        // moved: wrong locks, retry
                }
                return Optional.of(write.apply(locked));
            });
            if (result.isPresent()) {
                return result.get();
            }
        }
        throw new ConflictException("Booking " + bookingId + " is being changed by another request; please retry");
    }

    private Booking find(Long id) {
        return bookings.findById(id).orElseThrow(() -> new NotFoundException("Booking " + id + " not found"));
    }
}
