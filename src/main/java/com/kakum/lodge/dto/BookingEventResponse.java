package com.kakum.lodge.dto;

import com.kakum.lodge.model.BookingEventType;

import java.time.Instant;

/** One history entry; {@code before} is null for CREATED and {@code after} is null for CANCELLED. */
public record BookingEventResponse(long eventId, Long bookingId, BookingEventType type, Instant occurredAt,
                                   BookingResponse before, BookingResponse after) {
}
