package com.kakum.lodge.model;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class BookingOverlapTest {

    // Existing stay: nights of 20, 21 and 22 December; guest leaves the morning of the 23rd.
    private final Booking existing = new Booking(1L, 2L,
            LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 23), 2, "Guest", "000", BigDecimal.ONE);

    @ParameterizedTest(name = "{0} -> {1}: overlaps={2} ({3})")
    @CsvSource({
            "2026-12-17, 2026-12-20, false, adjacent before: leaves as the other arrives",
            "2026-12-23, 2026-12-26, false, adjacent after: arrives as the other leaves",
            "2026-12-10, 2026-12-15, false, entirely before",
            "2026-12-24, 2026-12-28, false, entirely after",
            "2026-12-18, 2026-12-21, true,  overlaps the first night",
            "2026-12-22, 2026-12-25, true,  overlaps the last night",
            "2026-12-21, 2026-12-22, true,  inside the existing stay",
            "2026-12-19, 2026-12-24, true,  contains the existing stay",
            "2026-12-20, 2026-12-23, true,  identical stay",
            "2026-12-22, 2026-12-23, true,  one-night stay on the last night",
            "2026-12-20, 2026-12-21, true,  one-night stay on the first night"
    })
    void detectsSharedNightsUsingHalfOpenIntervals(LocalDate checkIn, LocalDate checkOut,
                                                   boolean expected, String description) {
        assertThat(existing.overlaps(checkIn, checkOut)).as(description).isEqualTo(expected);
    }

    @ParameterizedTest(name = "symmetric for {0} -> {1}")
    @CsvSource({"2026-12-17, 2026-12-20", "2026-12-18, 2026-12-21", "2026-12-19, 2026-12-24", "2026-12-23, 2026-12-26"})
    void isSymmetric(LocalDate checkIn, LocalDate checkOut) {
        Booking other = new Booking(2L, 2L, checkIn, checkOut, 1, "Other", "111", BigDecimal.ONE);
        assertThat(other.overlaps(existing.getCheckIn(), existing.getCheckOut()))
                .isEqualTo(existing.overlaps(checkIn, checkOut));
    }
}
