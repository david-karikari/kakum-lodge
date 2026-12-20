package com.kakum.lodge.dto;

import com.kakum.lodge.model.BookingEventType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/**
 * One history entry; {@code before} is null for CREATED and {@code after} is null for CANCELLED.
 * Snapshots show the phone number masked to its last 4 characters.
 */
public record BookingEventResponse(
        @Schema(description = "Unique, and increasing in the order events were recorded across all bookings") long eventId,
        Long bookingId,
        BookingEventType type,
        Instant occurredAt,
        @Schema(description = "The booking before the change, phone masked; null for CREATED", nullable = true) BookingResponse before,
        @Schema(description = "The booking after the change, phone masked; null for CANCELLED", nullable = true) BookingResponse after) {
}
