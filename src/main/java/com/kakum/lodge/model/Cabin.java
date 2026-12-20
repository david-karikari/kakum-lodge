package com.kakum.lodge.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * A cabin. The nightly rate is always kept to 2 decimal places, so every response shows money the same
 * way ({@code 800} and {@code 800.5} are stored as {@code 800.00} and {@code 800.50}). The API already
 * rejects rates with more than 2 decimals, so no rounding happens for API input.
 */
public class Cabin {

    /** Money is kept in whole cents. */
    public static final int MONEY_SCALE = 2;

    private final Long id;
    private final String name;
    private final int sleeps;
    private final BigDecimal nightlyRate;

    public Cabin(Long id, String name, int sleeps, BigDecimal nightlyRate) {
        this.id = id;
        this.name = name;
        this.sleeps = sleeps;
        this.nightlyRate = nightlyRate == null ? null : nightlyRate.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public int getSleeps() { return sleeps; }
    public BigDecimal getNightlyRate() { return nightlyRate; }
}
