package com.kakum.lodge.service;

import com.kakum.lodge.model.Cabin;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Today's pricing: every night costs the cabin's nightly rate, whatever the date. */
@Component
public class FlatNightlyRate implements NightlyRatePolicy {

    @Override
    public BigDecimal rateFor(Cabin cabin, LocalDate night) {
        return cabin.getNightlyRate();
    }
}
