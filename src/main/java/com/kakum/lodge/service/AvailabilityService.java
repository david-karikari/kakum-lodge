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
 * Answers the front desk's question "which cabins can take this party for these dates, and at what price?"
 * using the same overlap rule, capacity rule and price calculation as booking creation.
 * <p>
 * Read-only and lock-free: the result is a snapshot. A cabin listed here can still be taken by another
 * request a moment later, in which case creating the booking returns 409 as usual.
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

    /** Free cabins that sleep at least {@code guests}, cheapest first (then by cabin id). */
    public List<CabinAvailabilityResponse> findAvailable(LocalDate checkIn, LocalDate checkOut, int guests) {
        BookingService.checkStayDates(checkIn, checkOut);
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
