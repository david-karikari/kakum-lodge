package com.kakum.lodge.mapper;

import com.kakum.lodge.dto.BookingEventResponse;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.service.BookingPriceCalculator;

/**
 * Turns booking entities into response DTOs, so entities never leave the service layer and
 * {@code BookingService} holds only the booking rules.
 */
public final class BookingMapper {

    private static final int VISIBLE_PHONE_DIGITS = 4;

    private BookingMapper() {
    }

    public static BookingResponse toResponse(Booking booking) {
        return new BookingResponse(booking.getId(), booking.getCabinId(), booking.getCheckIn(), booking.getCheckOut(),
                booking.getGuests(), booking.getGuestName(), booking.getPhone(),
                BookingPriceCalculator.nights(booking.getCheckIn(), booking.getCheckOut()), booking.getTotalPrice());
    }

    /**
     * History is readable by any caller (there is no authentication) and keeps every past version of a booking,
     * including cancelled ones, so its snapshots show the phone number masked to its last 4 digits. The full
     * number of an active booking is still available from {@code GET /api/bookings/{id}}.
     */
    public static BookingEventResponse toEventResponse(BookingEvent event) {
        return new BookingEventResponse(event.eventId(), event.bookingId(), event.type(), event.occurredAt(),
                event.before() == null ? null : toHistorySnapshot(event.before()),
                event.after() == null ? null : toHistorySnapshot(event.after()));
    }

    /** Keeps the last 4 characters, e.g. {@code 0241234567} → {@code ******4567}; shorter values are fully masked. */
    public static String maskPhone(String phone) {
        int visible = phone.length() > VISIBLE_PHONE_DIGITS ? VISIBLE_PHONE_DIGITS : 0;
        return "*".repeat(phone.length() - visible) + phone.substring(phone.length() - visible);
    }

    private static BookingResponse toHistorySnapshot(Booking booking) {
        BookingResponse full = toResponse(booking);
        return new BookingResponse(full.id(), full.cabinId(), full.checkIn(), full.checkOut(), full.guests(),
                full.guestName(), maskPhone(full.phone()), full.nights(), full.totalPrice());
    }
}
