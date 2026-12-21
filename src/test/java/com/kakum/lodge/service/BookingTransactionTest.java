package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEventType;
import com.kakum.lodge.repository.BookingHistoryRepository;
import com.kakum.lodge.support.DatabaseTest;
import com.kakum.lodge.support.ServiceFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static com.kakum.lodge.model.BookingEventType.CANCELLED;
import static com.kakum.lodge.model.BookingEventType.CREATED;
import static com.kakum.lodge.model.BookingEventType.UPDATED;
import static com.kakum.lodge.support.ServiceFixture.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * A write and its history event are one transaction: if the history cannot be written, the write is rolled
 * back too and the error propagates, so the API never reports a change the history does not show, nor stores
 * one it reported as failed. The same holds for the Idempotency-Key, which is stored only with its booking.
 */
@DatabaseTest
class BookingTransactionTest {

    @Autowired
    private ServiceFixture fx;

    @MockitoSpyBean
    private BookingHistoryRepository history;

    @Test
    void aFailedHistoryWriteRollsBackTheCreation() {
        failHistoryOn(CREATED);

        assertThatThrownBy(() -> fx.bookingService.create(request(3, "2027-01-08", "2027-01-09", 1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("history unavailable");

        assertThat(fx.bookings.findAll()).hasSize(2);
        assertThat(fx.bookings.findByCabinId(3L)).isEmpty();
    }

    @Test
    void aFailedHistoryWriteRollsBackTheUpdate() {
        failHistoryOn(UPDATED);
        Booking original = fx.bookings.findById(1L).orElseThrow();

        assertThatThrownBy(() -> fx.bookingService.update(1L, request(2, "2026-12-20", "2026-12-22", 1)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(fx.bookings.findById(1L)).contains(original);
    }

    @Test
    void aFailedHistoryWriteRollsBackTheCancellation() {
        failHistoryOn(CANCELLED);

        assertThatThrownBy(() -> fx.bookingService.delete(1L)).isInstanceOf(IllegalStateException.class);

        assertThat(fx.bookings.findById(1L)).isPresent();
        assertThat(fx.history.findByBookingId(1L)).isEmpty();
    }

    @Test
    void aRolledBackKeyedCreationStoresNoKeySoTheRetryCreatesTheBooking() {
        failHistoryOn(CREATED);
        BookingRequest r = request(3, "2027-01-08", "2027-01-09", 1);

        assertThatThrownBy(() -> fx.bookingService.create(r, "retry-me")).isInstanceOf(IllegalStateException.class);
        assertThat(fx.jdbc.sql("SELECT count(*) FROM idempotency_key").query(Integer.class).single()).isZero();

        reset(history);   // the history store is back
        BookingCreation retry = fx.bookingService.create(r, "retry-me");

        assertThat(retry.replayed()).isFalse();
        assertThat(fx.bookings.findByCabinId(3L)).hasSize(1);
    }

    private void failHistoryOn(BookingEventType type) {
        doThrow(new IllegalStateException("history unavailable"))
                .when(history).append(any(), eq(type), any(), any(), any());
    }
}
