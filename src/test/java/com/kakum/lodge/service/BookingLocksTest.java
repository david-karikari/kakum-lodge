package com.kakum.lodge.service;

import com.kakum.lodge.concurrency.CabinLockRegistry;
import com.kakum.lodge.config.SeedData;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Which cabin locks each kind of booking write takes. The retry behaviour itself is covered by
 * {@link LockRetryTest}. Seed booking 2: cabin 1, 2026-12-27..29.
 */
class BookingLocksTest {

    private final BookingRepository bookings = new BookingRepository();
    private final RecordingLockRegistry registry = new RecordingLockRegistry();
    private final BookingLocks locks = new BookingLocks(bookings, registry);

    @BeforeEach
    void seed() {
        new SeedData(new CabinRepository(), bookings, new BookingPriceCalculator(new FlatNightlyRate())).load();
    }

    @Test
    void aNewBookingHoldsItsCabinsLockWhileWriting() {
        String result = locks.forNewBooking(3L, () -> "written " + registry.heldNow);

        assertThat(result).isEqualTo("written [3]");
        assertThat(registry.heldNow).isNull();   // released afterwards
    }

    @Test
    void aChangeHoldsTheCurrentCabinsLockAndGetsTheBookingAsItIsUnderTheLock() {
        String result = locks.forExistingBooking(2L, null, current -> current.getId() + " in " + registry.heldNow);

        assertThat(result).isEqualTo("2 in [1]");
    }

    @Test
    void aMoveHoldsBothTheCurrentAndTheTargetCabinsLocks() {
        locks.forExistingBooking(2L, 3L, current -> Boolean.TRUE);

        assertThat(registry.requested).containsExactly(List.of(1L, 3L));
    }

    @Test
    void anUnknownBookingIs404AndTakesNoLock() {
        assertThatThrownBy(() -> locks.forExistingBooking(99L, null, current -> Boolean.TRUE))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Booking 99 not found");
        assertThat(registry.requested).isEmpty();
    }

    /** Records the cabin ids asked for, and which ones are held while the action runs. */
    private static final class RecordingLockRegistry extends CabinLockRegistry {
        private final List<List<Long>> requested = new ArrayList<>();
        private List<Long> heldNow;

        @Override
        public <T> T withCabinLocks(Collection<Long> cabinIds, Supplier<T> action) {
            requested.add(List.copyOf(cabinIds));
            return super.withCabinLocks(cabinIds, () -> {
                heldNow = List.copyOf(cabinIds);
                try {
                    return action.get();
                } finally {
                    heldNow = null;
                }
            });
        }
    }
}
