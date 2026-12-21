package com.kakum.lodge.service;

import com.kakum.lodge.exception.BadRequestException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/** The rules every stay must meet, shared by bookings and availability searches. */
public final class StayDates {

    /**
     * Longest stay accepted, in nights. Pricing walks the stay night by night under the cabin lock, so an
     * unbounded stay (or a typo such as 2207 for 2027) could hold the lock for minutes and block the cabin.
     */
    public static final int MAX_NIGHTS = 365;

    private StayDates() {
    }

    /**
     * Check-out must be after check-in, and the stay at most {@link #MAX_NIGHTS} nights.
     *
     * @throws BadRequestException if either rule is broken
     */
    public static void check(LocalDate checkIn, LocalDate checkOut) {
        if (!checkOut.isAfter(checkIn)) {
            throw new BadRequestException("Check-out must be after check-in",
                    Map.of("checkOut", "must be after check-in"));
        }
        if (ChronoUnit.DAYS.between(checkIn, checkOut) > MAX_NIGHTS) {
            throw new BadRequestException("Stay is too long",
                    Map.of("checkOut", "must be at most " + MAX_NIGHTS + " nights after check-in"));
        }
    }
}
