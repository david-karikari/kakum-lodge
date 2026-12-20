package com.kakum.lodge.dto;

import com.kakum.lodge.model.BookingEventType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/** One history entry; {@code before} is null for CREATED and {@code after} is null for CANCELLED. */
public record BookingEventResponse(
        @Schema(description = "Increasing across all bookings; orders events") long eventId,
        Long bookingId,
        BookingEventType type,
        Instant occurredAt,
        @Schema(description = "The booking before the change; null for CREATED", nullable = true) BookingResponse before,
        @Schema(description = "The booking after the change; null for CANCELLED", nullable = true) BookingResponse after) {
}
