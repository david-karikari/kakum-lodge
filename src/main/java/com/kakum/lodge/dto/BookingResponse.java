package com.kakum.lodge.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;

/** The original seven fields are unchanged; {@code nights} and {@code totalPrice} are appended. */
public record BookingResponse(
        Long id,
        Long cabinId,
        @Schema(description = "First night of the stay") LocalDate checkIn,
        @Schema(description = "Departure day; not a night of the stay") LocalDate checkOut,
        int guests,
        String guestName,
        String phone,
        @Schema(description = "Number of nights in [checkIn, checkOut)", example = "3") int nights,
        @Schema(description = "Price agreed when the stay was booked or last re-dated; not affected by later cabin rate changes",
                example = "2700.00") BigDecimal totalPrice) {
}
