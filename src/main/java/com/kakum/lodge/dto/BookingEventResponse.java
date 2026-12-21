package com.kakum.lodge.dto;

import com.kakum.lodge.model.BookingEventType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

public record BookingEventResponse(
        @Schema(description = "Unique; increases with each change to the same booking") long eventId,
        Long bookingId,
        BookingEventType type,
        Instant occurredAt,
        @Schema(description = "The booking before the change, phone masked; null for CREATED", nullable = true) BookingResponse before,
        @Schema(description = "The booking after the change, phone masked; null for CANCELLED", nullable = true) BookingResponse after) {
}
