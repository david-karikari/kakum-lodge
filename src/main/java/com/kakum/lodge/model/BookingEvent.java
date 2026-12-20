package com.kakum.lodge.model;

import java.time.Instant;

/**
 * One entry in a booking's append-only history. {@link Booking} is immutable, so the snapshots are
 * safe to keep as they are.
 *
 * @param eventId    unique, and increasing in the order events were appended across all bookings
 *                   ({@link com.kakum.lodge.repository.BookingHistoryRepository} assigns it under one lock)
 * @param before     the booking before the change; {@code null} for {@link BookingEventType#CREATED}
 * @param after      the booking after the change; {@code null} for {@link BookingEventType#CANCELLED}
 */
public record BookingEvent(long eventId, Long bookingId, BookingEventType type, Instant occurredAt,
                           Booking before, Booking after) {
}
