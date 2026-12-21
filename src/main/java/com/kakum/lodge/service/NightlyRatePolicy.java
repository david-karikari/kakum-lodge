package com.kakum.lodge.service;

import com.kakum.lodge.model.Cabin;

import java.math.BigDecimal;
import java.time.LocalDate;

/** What one night costs. Seasonal pricing is a new implementation registered in place of {@link FlatNightlyRate}. */
@FunctionalInterface
public interface NightlyRatePolicy {

    BigDecimal rateFor(Cabin cabin, LocalDate night);
}
