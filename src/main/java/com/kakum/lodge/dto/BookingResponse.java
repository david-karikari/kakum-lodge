package com.kakum.lodge.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** The original seven fields are unchanged; {@code nights} and {@code totalPrice} are appended. */
public record BookingResponse(Long id, Long cabinId, LocalDate checkIn, LocalDate checkOut,
                              int guests, String guestName, String phone,
                              int nights, BigDecimal totalPrice) {
}
