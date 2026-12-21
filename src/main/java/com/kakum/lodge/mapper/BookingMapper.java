package com.kakum.lodge.mapper;

import com.kakum.lodge.dto.BookingEventResponse;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.service.BookingPriceCalculator;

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
     * History keeps every past version of a booking, including cancelled ones, and has no access control, so its
     * snapshots mask the phone number.
     */
    public static BookingEventResponse toEventResponse(BookingEvent event) {
        return new BookingEventResponse(event.eventId(), event.bookingId(), event.type(), event.occurredAt(),
                event.before() == null ? null : toHistorySnapshot(event.before()),
                event.after() == null ? null : toHistorySnapshot(event.after()));
    }

    /** {@code 0241234567} → {@code ******4567}; values of 4 characters or fewer are fully masked. */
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
