package com.kakum.lodge.config;

import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import com.kakum.lodge.service.BookingPriceCalculator;
import com.kakum.lodge.service.FlatNightlyRate;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** The seed file loads the documented demo data, with prices from the real calculator. */
class SeedDataTest {

    @Test
    void loadsTheThreeCabinsAndTwoPricedBookings() {
        CabinRepository cabins = new CabinRepository();
        BookingRepository bookings = new BookingRepository();

        new SeedData(cabins, bookings, new BookingPriceCalculator(new FlatNightlyRate())).load();

        assertThat(cabins.findAll()).extracting(Cabin::getId, Cabin::getName, Cabin::getSleeps)
                .containsExactly(
                        tuple(1L, "Canopy", 2),
                        tuple(2L, "Riverside", 4),
                        tuple(3L, "Forest Family", 6));
        assertThat(cabins.findById(1L).orElseThrow().getNightlyRate()).isEqualByComparingTo("650.00");

        Booking first = bookings.findById(1L).orElseThrow();
        assertThat(first.getCabinId()).isEqualTo(2L);
        assertThat(first.getCheckIn()).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(first.getTotalPrice()).isEqualByComparingTo("2700.00");
        assertThat(bookings.findById(2L).orElseThrow().getTotalPrice()).isEqualByComparingTo("1300.00");
    }
}
