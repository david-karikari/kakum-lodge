package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingResponse;

/** {@code replayed}: the response of an earlier request with the same Idempotency-Key; nothing was created. */
public record BookingCreation(BookingResponse booking, boolean replayed) {
}
