package com.kakum.lodge.service;

import com.kakum.lodge.concurrency.CabinLockRegistry;
import com.kakum.lodge.dto.BookingEventResponse;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.repository.BookingHistoryRepository;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.support.ServiceFixture;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

import static com.kakum.lodge.model.BookingEventType.CANCELLED;
import static com.kakum.lodge.model.BookingEventType.UPDATED;
import static com.kakum.lodge.support.ServiceFixture.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Read-lock-recheck-retry, exercised deterministically. Update and cancel read the booking's cabin without a
 * lock, lock that cabin, then re-read. These tests move the booking to another cabin in exactly that gap,
 * as a concurrent request could, and check that the service notices, retries with the right lock, and gives
 * up with a 409 after {@link BookingService#MAX_LOCK_ATTEMPTS} attempts.
 * Seed booking 2: cabin 1, 2026-12-27..29, 2 guests.
 */
class LockRetryTest {

    private final BookingRepository bookings = new BookingRepository();
    private final MovingLockRegistry locks = new MovingLockRegistry(bookings, 2L);
    private final ServiceFixture fx = new ServiceFixture(bookings, new BookingHistoryRepository(), locks);

    @Test
    void cancellationRetriesUnderTheLockOfTheCabinTheBookingMovedTo() {
        locks.movesLeft = 1;

        fx.bookingService.delete(2L);

        assertThat(locks.requested).containsExactly(List.of(1L), List.of(3L));
        assertThat(bookings.findById(2L)).isEmpty();
        List<BookingEventResponse> history = fx.bookingService.history(2L);
        assertThat(history).extracting(BookingEventResponse::type).containsExactly(CANCELLED);
        assertThat(history.getFirst().before().cabinId()).isEqualTo(3L);
    }

    @Test
    void updateRetriesUnderTheLocksOfTheCurrentAndTargetCabins() {
        locks.movesLeft = 1;

        fx.bookingService.update(2L, request(2, "2027-02-01", "2027-02-03", 2));

        assertThat(locks.requested).containsExactly(List.of(1L, 2L), List.of(3L, 2L));
        assertThat(bookings.findById(2L).orElseThrow().getCabinId()).isEqualTo(2L);
        List<BookingEventResponse> history = fx.bookingService.history(2L);
        assertThat(history).extracting(BookingEventResponse::type).containsExactly(UPDATED);
        assertThat(history.getFirst().before().cabinId()).isEqualTo(3L);
    }

    @Test
    void aBookingThatKeepsMovingIsRejectedWith409AfterTheMaximumAttemptsAndNothingIsCancelled() {
        locks.movesLeft = Integer.MAX_VALUE;

        assertThatThrownBy(() -> fx.bookingService.delete(2L))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Booking 2 is being changed by another request; please retry");

        assertThat(locks.requested).hasSize(BookingService.MAX_LOCK_ATTEMPTS);
        assertThat(bookings.findById(2L)).isPresent();
        assertThat(fx.bookingService.history(2L)).isEmpty();
    }

    /**
     * Before taking the locks, moves the booking to another cabin (1 ↔ 3) while {@code movesLeft > 0},
     * simulating a concurrent request that won the race. Records which cabins were asked for.
     */
    private static final class MovingLockRegistry extends CabinLockRegistry {
        private final BookingRepository bookings;
        private final long bookingId;
        private final List<List<Long>> requested = new ArrayList<>();
        private int movesLeft;

        MovingLockRegistry(BookingRepository bookings, long bookingId) {
            this.bookings = bookings;
            this.bookingId = bookingId;
        }

        @Override
        public <T> T withCabinLocks(Collection<Long> cabinIds, Supplier<T> action) {
            requested.add(List.copyOf(cabinIds));
            if (movesLeft > 0) {
                movesLeft--;
                Booking b = bookings.findById(bookingId).orElseThrow();
                long otherCabin = b.getCabinId() == 1L ? 3L : 1L;
                bookings.save(new Booking(b.getId(), otherCabin, b.getCheckIn(), b.getCheckOut(),
                        b.getGuests(), b.getGuestName(), b.getPhone(), b.getTotalPrice()));
            }
            return super.withCabinLocks(cabinIds, action);
        }
    }
}
