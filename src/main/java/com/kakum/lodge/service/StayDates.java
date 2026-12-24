package com.kakum.lodge.service;

import com.kakum.lodge.exception.BadRequestException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/** The rules every stay must meet, shared by bookings and availability searches. */
public final class StayDates {

    /** Pricing walks the stay night by night while holding the cabin's lock, so a typo such as 2207 must not get there. */
    public static final int MAX_NIGHTS = 365;

    /** Dates outside these years have no YYYY-MM-DD form, and the database cannot store the most extreme ones. */
    private static final int MIN_YEAR = 1;
    private static final int MAX_YEAR = 9999;

    private StayDates() {
    }

    /**
     * @throws BadRequestException unless both years are 1 to 9999, and check-out is after check-in and at most
     *                             {@link #MAX_NIGHTS} nights later
     */
    public static void check(LocalDate checkIn, LocalDate checkOut) {
        checkYear("checkIn", checkIn);
        checkYear("checkOut", checkOut);
        if (!checkOut.isAfter(checkIn)) {
            throw new BadRequestException("Check-out must be after check-in",
                    Map.of("checkOut", "must be after check-in"));
        }
        if (ChronoUnit.DAYS.between(checkIn, checkOut) > MAX_NIGHTS) {
            throw new BadRequestException("Stay is too long",
                    Map.of("checkOut", "must be at most " + MAX_NIGHTS + " nights after check-in"));
        }
    }

    private static void checkYear(String field, LocalDate date) {
        if (date.getYear() < MIN_YEAR || date.getYear() > MAX_YEAR) {
            throw new BadRequestException("Date is out of range",
                    Map.of(field, "must be between the years " + MIN_YEAR + " and " + MAX_YEAR));
        }
    }
}
