package com.kakum.lodge.service;

import com.kakum.lodge.model.Cabin;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class BookingPriceCalculatorTest {

    private final BookingPriceCalculator calculator = new BookingPriceCalculator();
    private final LocalDate dec20 = LocalDate.of(2026, 12, 20);

    @Test
    void pricesEveryNightOfAHalfOpenStay() {
        Cabin riverside = new Cabin(2L, "Riverside", 4, new BigDecimal("900.00"));
        assertThat(calculator.totalFor(riverside, dec20, dec20.plusDays(3))).isEqualByComparingTo("2700.00");
        assertThat(BookingPriceCalculator.nights(dec20, dec20.plusDays(3))).isEqualTo(3);
    }

    @Test
    void oneNightCostsOneNightlyRate() {
        Cabin canopy = new Cabin(1L, "Canopy", 2, new BigDecimal("650.00"));
        assertThat(calculator.totalFor(canopy, dec20, dec20.plusDays(1))).isEqualByComparingTo("650.00");
    }

    @Test
    void keepsExactDecimalAmountsWithScaleTwo() {
        Cabin cabin = new Cabin(9L, "Pence", 2, new BigDecimal("650.55"));
        BigDecimal total = calculator.totalFor(cabin, dec20, dec20.plusDays(3));
        assertThat(total).isEqualTo(new BigDecimal("1951.65"));  // exact, scale 2
        assertThat(total.scale()).isEqualTo(2);
    }

    @Test
    void roundsHalfUpToTwoDecimalPlaces() {
        Cabin cabin = new Cabin(9L, "Odd", 2, new BigDecimal("100.005"));
        assertThat(calculator.totalFor(cabin, dec20, dec20.plusDays(1))).isEqualTo(new BigDecimal("100.01"));
    }

    @Test
    void wholeNumberRatesAreReturnedWithTwoDecimalPlaces() {
        Cabin cabin = new Cabin(9L, "Whole", 2, new BigDecimal("800"));
        assertThat(calculator.totalFor(cabin, dec20, dec20.plusDays(2))).isEqualTo(new BigDecimal("1600.00"));
    }

    @Test
    void seededBookingPricesMatchTheCalculator() {
        Cabin riverside = new Cabin(2L, "Riverside", 4, new BigDecimal("900.00"));
        Cabin canopy = new Cabin(1L, "Canopy", 2, new BigDecimal("650.00"));
        assertThat(calculator.totalFor(riverside, LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 23)))
                .isEqualTo(new BigDecimal("2700.00"));
        assertThat(calculator.totalFor(canopy, LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 29)))
                .isEqualTo(new BigDecimal("1300.00"));
    }

    @Test
    void seasonalPricingOnlyNeedsToOverrideNightlyRateFor() {
        BookingPriceCalculator weekendSurcharge = new BookingPriceCalculator() {
            @Override
            protected BigDecimal nightlyRateFor(Cabin cabin, LocalDate night) {
                boolean weekend = night.getDayOfWeek().getValue() >= 6;
                return weekend ? cabin.getNightlyRate().add(new BigDecimal("100.00")) : cabin.getNightlyRate();
            }
        };
        Cabin cabin = new Cabin(1L, "Canopy", 2, new BigDecimal("650.00"));

        // Thu 2027-01-07 to Sun 2027-01-10: Thu, Fri at 650.00; Sat at 750.00.
        assertThat(weekendSurcharge.totalFor(cabin, LocalDate.of(2027, 1, 7), LocalDate.of(2027, 1, 10)))
                .isEqualByComparingTo("2050.00");
    }
}
