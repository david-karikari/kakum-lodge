package com.kakum.lodge.model;

import java.time.Instant;

/**
 * One entry in a booking's append-only history.
 *
 * @param eventId unique; increases with each change to the same booking
 * @param before  {@code null} for {@link BookingEventType#CREATED}
 * @param after   {@code null} for {@link BookingEventType#CANCELLED}
 */
public record BookingEvent(long eventId, Long bookingId, BookingEventType type, Instant occurredAt,
                           Booking before, Booking after) {
}
