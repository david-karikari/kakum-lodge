package com.kakum.lodge.service;

import com.kakum.lodge.model.Cabin;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Prices a stay night by night over {@code [checkIn, checkOut)}.
 * <p>
 * Every night currently costs the cabin's nightly rate. Seasonal pricing only needs to override or change
 * {@link #nightlyRateFor(Cabin, LocalDate)}, which is {@code protected} for that reason; summing per night already
 * handles stays that cross a season boundary.
 */
@Component
public class BookingPriceCalculator {

    static final int MONEY_SCALE = Cabin.MONEY_SCALE;

    public BigDecimal totalFor(Cabin cabin, LocalDate checkIn, LocalDate checkOut) {
        return checkIn.datesUntil(checkOut)
                .map(night -> nightlyRateFor(cabin, night))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    public static int nights(LocalDate checkIn, LocalDate checkOut) {
        return Math.toIntExact(ChronoUnit.DAYS.between(checkIn, checkOut));
    }

    /** The price of one night in {@code cabin}. The extension point for seasonal or date-based rates. */
    protected BigDecimal nightlyRateFor(Cabin cabin, LocalDate night) {
        return cabin.getNightlyRate();
    }
}
