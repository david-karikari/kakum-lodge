package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.dto.CabinAvailabilityResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.support.DatabaseTest;
import com.kakum.lodge.support.ServiceFixture;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.kakum.lodge.support.ServiceFixture.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Availability search. Seeds: cabin 1 Canopy (sleeps 2, 650.00), cabin 2 Riverside (4, 900.00),
 * cabin 3 Forest Family (6, 1200.00); booking 1 holds cabin 2 for 2026-12-20..23, booking 2 cabin 1 for 2026-12-27..29.
 */
@DatabaseTest
class AvailabilityServiceTest {

    @Autowired
    private ServiceFixture fx;

    private List<CabinAvailabilityResponse> search(String checkIn, String checkOut, int guests) {
        return fx.availabilityService.findAvailable(LocalDate.parse(checkIn), LocalDate.parse(checkOut), guests);
    }

    @Test
    void listsEveryFreeCabinCheapestFirstWithANightlyPricedQuote() {
        List<CabinAvailabilityResponse> result = search("2027-01-08", "2027-01-11", 2);

        assertThat(result).extracting(CabinAvailabilityResponse::cabinId).containsExactly(1L, 2L, 3L);
        assertThat(result).extracting(CabinAvailabilityResponse::totalPrice)
                .containsExactly(new BigDecimal("1950.00"), new BigDecimal("2700.00"), new BigDecimal("3600.00"));
        assertThat(result).allSatisfy(c -> assertThat(c.nights()).isEqualTo(3));
        assertThat(result.get(2).name()).isEqualTo("Forest Family");
        assertThat(result.get(2).sleeps()).isEqualTo(6);
    }

    @Test
    void excludesACabinBookedForAnyNightOfTheStay() {
        assertThat(search("2026-12-22", "2026-12-23", 1)).extracting(CabinAvailabilityResponse::cabinId)
                .containsExactly(1L, 3L);
        assertThat(search("2026-12-15", "2026-12-31", 1)).extracting(CabinAvailabilityResponse::cabinId)
                .containsExactly(3L);
    }

    @Test
    void backToBackStaysCountAsFree() {
        assertThat(search("2026-12-23", "2026-12-25", 1)).extracting(CabinAvailabilityResponse::cabinId).contains(2L);
        assertThat(search("2026-12-18", "2026-12-20", 1)).extracting(CabinAvailabilityResponse::cabinId).contains(2L);
    }

    @Test
    void excludesCabinsTooSmallForTheParty() {
        assertThat(search("2027-01-08", "2027-01-11", 4)).extracting(CabinAvailabilityResponse::cabinId)
                .containsExactly(2L, 3L);
        assertThat(search("2027-01-08", "2027-01-11", 6)).extracting(CabinAvailabilityResponse::cabinId)
                .containsExactly(3L);
        assertThat(search("2027-01-08", "2027-01-11", 7)).isEmpty();
    }

    @Test
    void theQuoteIsThePriceTheBookingThenGets() {
        CabinAvailabilityResponse quote = search("2027-02-01", "2027-02-04", 5).getFirst();

        BookingResponse booked = fx.bookingService.create(request(quote.cabinId(), "2027-02-01", "2027-02-04", 5));

        assertThat(booked.totalPrice()).isEqualTo(quote.totalPrice());
        assertThat(booked.nights()).isEqualTo(quote.nights());
    }

    @Test
    void reflectsNewAndCancelledBookings() {
        fx.bookingService.create(request(1, "2027-02-01", "2027-02-03", 2));
        assertThat(search("2027-02-02", "2027-02-04", 1)).extracting(CabinAvailabilityResponse::cabinId)
                .containsExactly(2L, 3L);

        fx.bookingService.delete(1L);
        assertThat(search("2026-12-21", "2026-12-22", 1)).extracting(CabinAvailabilityResponse::cabinId)
                .containsExactly(1L, 2L, 3L);
    }

    @Test
    void appliesTheSameStayRulesAsBookingAndRequiresAtLeastOneGuest() {
        assertThatThrownBy(() -> search("2027-01-08", "2027-01-08", 1))
                .isInstanceOf(BadRequestException.class).hasMessage("Check-out must be after check-in")
                .satisfies(e -> assertThat(((BadRequestException) e).getFields())
                        .containsEntry("checkOut", "must be after check-in"));
        assertThatThrownBy(() -> search("2027-01-01", "2028-01-02", 1))
                .isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((BadRequestException) e).getFields()).containsKey("checkOut"));
        assertThatThrownBy(() -> search("2027-01-08", "2027-01-11", 0))
                .isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((BadRequestException) e).getFields())
                        .containsEntry("guests", "must be at least 1"));
    }

    @Test
    void searchingChangesNothing() {
        int bookingsBefore = fx.bookings.findAll().size();
        search("2027-01-08", "2027-01-11", 2);
        assertThat(fx.bookings.findAll()).hasSize(bookingsBefore);
        assertThat(fx.history.findByBookingId(1L)).isEmpty();
    }
}
