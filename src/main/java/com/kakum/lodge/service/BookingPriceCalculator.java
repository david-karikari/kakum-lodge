package com.kakum.lodge.service;

import com.kakum.lodge.model.Cabin;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Prices a stay night by night over {@code [checkIn, checkOut)}, asking the {@link NightlyRatePolicy} for
 * each night. Summing per night already handles stays that cross a season boundary, so seasonal pricing is
 * a new policy, not a change here.
 */
@Component
public class BookingPriceCalculator {

    static final int MONEY_SCALE = Cabin.MONEY_SCALE;

    private final NightlyRatePolicy ratePolicy;

    public BookingPriceCalculator(NightlyRatePolicy ratePolicy) {
        this.ratePolicy = ratePolicy;
    }

    public BigDecimal totalFor(Cabin cabin, LocalDate checkIn, LocalDate checkOut) {
        return checkIn.datesUntil(checkOut)
                .map(night -> ratePolicy.rateFor(cabin, night))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    public static int nights(LocalDate checkIn, LocalDate checkOut) {
        return Math.toIntExact(ChronoUnit.DAYS.between(checkIn, checkOut));
    }
}
