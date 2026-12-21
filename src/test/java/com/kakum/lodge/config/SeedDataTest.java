package com.kakum.lodge.config;

import com.kakum.lodge.dto.CabinRequest;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.service.BookingPriceCalculator;
import com.kakum.lodge.support.DatabaseTest;
import com.kakum.lodge.support.ServiceFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@DatabaseTest
class SeedDataTest {

    @Autowired
    private ServiceFixture fx;
    @Autowired
    private SeedData seedData;
    @Autowired
    private BookingPriceCalculator priceCalculator;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void resetLoadsTheThreeCabinsAndTwoPricedBookingsWithIdsFromOne() {
        fx.bookingService.create(ServiceFixture.request(3, "2027-01-08", "2027-01-09", 1));

        seedData.reset();

        assertThat(fx.cabins.findAll()).extracting(Cabin::getId, Cabin::getName, Cabin::getSleeps)
                .containsExactly(
                        tuple(1L, "Canopy", 2),
                        tuple(2L, "Riverside", 4),
                        tuple(3L, "Forest Family", 6));
        assertThat(fx.cabins.findById(1L).orElseThrow().getNightlyRate()).isEqualByComparingTo("650.00");

        Booking first = fx.bookings.findById(1L).orElseThrow();
        assertThat(first.getCabinId()).isEqualTo(2L);
        assertThat(first.getCheckIn()).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(first.getTotalPrice()).isEqualByComparingTo("2700.00");
        assertThat(fx.bookings.findById(2L).orElseThrow().getTotalPrice()).isEqualByComparingTo("1300.00");
        assertThat(fx.bookings.findAll()).hasSize(2);
        assertThat(fx.history.findByBookingId(3L)).isEmpty();
    }

    @Test
    void ifEmptyKeepsExistingDataOnRestart() {
        fx.cabinService.update(1L, new CabinRequest("Canopy Deluxe", 2, new BigDecimal("700.00")));

        startWith(SeedData.Mode.IF_EMPTY);

        assertThat(fx.cabins.findAll()).hasSize(3);
        assertThat(fx.cabins.findById(1L).orElseThrow().getName()).isEqualTo("Canopy Deluxe");
        assertThat(fx.bookings.findAll()).hasSize(2);
    }

    @Test
    void ifEmptyLoadsTheSeedIntoAnEmptyDatabaseAndNoneLoadsNothing() {
        fx.jdbc.sql("TRUNCATE booking_event, idempotency_key, booking, cabin RESTART IDENTITY").update();

        startWith(SeedData.Mode.NONE);
        assertThat(fx.cabins.findAll()).isEmpty();

        startWith(SeedData.Mode.IF_EMPTY);
        assertThat(fx.cabins.findAll()).hasSize(3);
        assertThat(fx.bookings.findAll()).hasSize(2);
    }

    private void startWith(SeedData.Mode mode) {
        new SeedData(fx.cabins, fx.bookings, priceCalculator, fx.jdbc, transactionManager, mode)
                .run(new DefaultApplicationArguments());
    }
}
