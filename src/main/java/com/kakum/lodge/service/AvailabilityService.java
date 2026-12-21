package com.kakum.lodge.service;

import com.kakum.lodge.dto.CabinAvailabilityResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Applies the booking rules (overlap, capacity, price) without booking. The result is a snapshot: a cabin listed
 * here can be taken a moment later, and that booking attempt then gets the usual 409.
 */
@Service
public class AvailabilityService {

    private final CabinRepository cabins;
    private final BookingRepository bookings;
    private final BookingPriceCalculator priceCalculator;

    public AvailabilityService(CabinRepository cabins, BookingRepository bookings,
                               BookingPriceCalculator priceCalculator) {
        this.cabins = cabins;
        this.bookings = bookings;
        this.priceCalculator = priceCalculator;
    }

    public List<CabinAvailabilityResponse> findAvailable(LocalDate checkIn, LocalDate checkOut, int guests) {
        StayDates.check(checkIn, checkOut);
        if (guests < 1) {
            throw new BadRequestException("Invalid request", Map.of("guests", "must be at least 1"));
        }
        List<Booking> active = bookings.findAll();
        int nights = BookingPriceCalculator.nights(checkIn, checkOut);
        return cabins.findAll().stream()
                .filter(cabin -> cabin.getSleeps() >= guests)
                .filter(cabin -> isFree(cabin, active, checkIn, checkOut))
                .map(cabin -> new CabinAvailabilityResponse(cabin.getId(), cabin.getName(), cabin.getSleeps(),
                        nights, priceCalculator.totalFor(cabin, checkIn, checkOut)))
                .sorted(Comparator.comparing(CabinAvailabilityResponse::totalPrice)
                        .thenComparing(CabinAvailabilityResponse::cabinId))
                .toList();
    }

    private static boolean isFree(Cabin cabin, List<Booking> active, LocalDate checkIn, LocalDate checkOut) {
        return active.stream()
                .noneMatch(b -> b.getCabinId().equals(cabin.getId()) && b.overlaps(checkIn, checkOut));
    }
}
