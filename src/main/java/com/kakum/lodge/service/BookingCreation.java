package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingResponse;

/**
 * Outcome of a create request: the booking response and whether it was replayed from an earlier
 * request with the same Idempotency-Key (in which case nothing new was created).
 */
public record BookingCreation(BookingResponse booking, boolean replayed) {
}
