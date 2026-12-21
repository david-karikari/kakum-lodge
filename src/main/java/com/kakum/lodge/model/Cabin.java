package com.kakum.lodge.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** The nightly rate is kept in whole cents, so {@code 800} is stored and shown as {@code 800.00}. */
public class Cabin {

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
