package com.kakum.lodge.service;

import com.kakum.lodge.model.Cabin;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Decides what one night in a cabin costs. This is the seam for seasonal pricing: a seasonal policy is a new
 * implementation registered as the Spring bean in place of {@link FlatNightlyRate}, and neither
 * {@link BookingPriceCalculator} nor the booking code changes.
 */
@FunctionalInterface
public interface NightlyRatePolicy {

    /** The price of the night that starts on {@code night} in {@code cabin}. */
    BigDecimal rateFor(Cabin cabin, LocalDate night);
}
