package com.kakum.lodge.service;

import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.support.DatabaseTest;
import com.kakum.lodge.support.ServiceFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Which rows each kind of write locks, checked from a second transaction that tries to lock the same rows
 * without waiting. Seed: booking 1 in cabin 2, booking 2 in cabin 1.
 */
@DatabaseTest
class BookingLocksTest {

    @Autowired
    private ServiceFixture fx;
    @Autowired
    private BookingLocks locks;

    @Test
    void aNewBookingHoldsItsCabinsRowLockWhileWriting() {
        List<Boolean> locked = fx.newTransaction.execute(status -> locks.forNewBooking(3L, () -> List.of(
                fx.isRowLockedElsewhere("cabin", 3), fx.isRowLockedElsewhere("cabin", 1))));

        assertThat(locked).containsExactly(true, false);
        assertThat(fx.isRowLockedElsewhere("cabin", 3)).as("released at commit").isFalse();
    }

    @Test
    void aChangeLocksTheBookingAndItsCurrentCabinAndGetsTheBookingAsItIsNow() {
        String result = fx.newTransaction.execute(status -> locks.forExistingBooking(2L, null, current ->
                current.getId() + " in cabin " + current.getCabinId()
                        + " booking locked=" + fx.isRowLockedElsewhere("booking", 2)
                        + " cabin1 locked=" + fx.isRowLockedElsewhere("cabin", 1)
                        + " cabin2 locked=" + fx.isRowLockedElsewhere("cabin", 2)));

        assertThat(result).isEqualTo("2 in cabin 1 booking locked=true cabin1 locked=true cabin2 locked=false");
    }

    @Test
    void aMoveLocksBothTheCurrentAndTheTargetCabins() {
        List<Boolean> locked = fx.newTransaction.execute(status -> locks.forExistingBooking(2L, 3L, current -> List.of(
                fx.isRowLockedElsewhere("cabin", 1), fx.isRowLockedElsewhere("cabin", 3), fx.isRowLockedElsewhere("cabin", 2))));

        assertThat(locked).containsExactly(true, true, false);
    }

    @Test
    void anUnknownBookingIs404AndLocksNoCabin() {
        assertThatThrownBy(() -> fx.newTransaction.execute(status ->
                locks.forExistingBooking(99L, 1L, current -> Boolean.TRUE)))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Booking 99 not found");
    }

    @Test
    void refusesToRunOutsideATransactionBecauseTheLocksWouldBeReleasedAtOnce() {
        assertThatThrownBy(() -> locks.forNewBooking(3L, () -> Boolean.TRUE))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> locks.forExistingBooking(1L, null, current -> Boolean.TRUE))
                .isInstanceOf(IllegalTransactionStateException.class);
    }
}
