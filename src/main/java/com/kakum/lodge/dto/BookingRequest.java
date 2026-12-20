package com.kakum.lodge.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

/**
 * A booking as sent by the front desk. Field-level rules are Bean Validation annotations; the rules that
 * compare fields or need the cabin (dates, stay length, capacity) are checked in {@code BookingService}
 * and only described here for the OpenAPI document.
 */
public record BookingRequest(
        @Schema(description = "Cabin to book; must exist (404 otherwise)", example = "3")
        @NotNull Long cabinId,
        @Schema(description = "First night of the stay", example = "2027-03-01")
        @NotNull LocalDate checkIn,
        @Schema(description = "Departure day, not a night of the stay. Must be after checkIn and at most 365 nights later (400 otherwise)",
                example = "2027-03-04")
        @NotNull LocalDate checkOut,
        @Schema(description = "At least 1 and at most the cabin's sleeps (400 otherwise)", example = "4")
        @Min(1) int guests,
        @Schema(example = "Ama Mensah")
        @NotBlank String guestName,
        @Schema(example = "0241234567")
        @NotBlank String phone) {
}
