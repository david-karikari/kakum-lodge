package com.kakum.lodge.support;

import com.kakum.lodge.concurrency.CabinLockRegistry;
import com.kakum.lodge.config.SeedData;
import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.repository.BookingHistoryRepository;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import com.kakum.lodge.service.AvailabilityService;
import com.kakum.lodge.service.BookingLocks;
import com.kakum.lodge.service.BookingPriceCalculator;
import com.kakum.lodge.service.FlatNightlyRate;
import com.kakum.lodge.service.BookingService;
import com.kakum.lodge.service.CabinService;
import com.kakum.lodge.service.IdempotencyRegistry;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

/**
 * The real services and repositories wired by hand, with fresh seed data (loaded by the real {@link SeedData})
 * and a controllable clock.
 * Lets service and concurrency tests run without a Spring context, so they can repeat many rounds cheaply.
 * Seed data: cabins 1 Canopy (sleeps 2, 650.00), 2 Riverside (4, 900.00), 3 Forest Family (6, 1200.00);
 * bookings 1 (cabin 2, 2026-12-20..23) and 2 (cabin 1, 2026-12-27..29).
 */
public class ServiceFixture {

    public final MutableClock clock = new MutableClock(Instant.parse("2026-12-20T08:00:00Z"));
    public final CabinRepository cabins = new CabinRepository();
    public final BookingRepository bookings;
    public final BookingHistoryRepository history;
    public final CabinLockRegistry locks;
    public final IdempotencyRegistry idempotency = new IdempotencyRegistry(clock, Duration.ofHours(24));
    public final BookingService bookingService;
    public final CabinService cabinService;
    public final AvailabilityService availabilityService;

    public ServiceFixture() {
        this(new BookingHistoryRepository());
    }

    public ServiceFixture(BookingHistoryRepository history) {
        this(new BookingRepository(), history, new CabinLockRegistry());
    }

    /** Lets a test substitute a component, e.g. one that fails or simulates a concurrent change. */
    public ServiceFixture(BookingRepository bookings, BookingHistoryRepository history, CabinLockRegistry locks) {
        this.bookings = bookings;
        this.history = history;
        this.locks = locks;
        new SeedData(cabins, bookings, new BookingPriceCalculator(new FlatNightlyRate())).load();
        this.bookingService = new BookingService(bookings, cabins, new BookingPriceCalculator(new FlatNightlyRate()), new BookingLocks(bookings, locks),
                idempotency, history, clock);
        this.cabinService = new CabinService(cabins, bookings, locks);
        this.availabilityService = new AvailabilityService(cabins, bookings, new BookingPriceCalculator(new FlatNightlyRate()));
    }

    public static BookingRequest request(long cabinId, String checkIn, String checkOut, int guests) {
        return new BookingRequest(cabinId, LocalDate.parse(checkIn), LocalDate.parse(checkOut), guests,
                "Test Guest", "0200000000");
    }
}
