package com.kakum.lodge.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * A booking as sent by the front desk. Field-level rules are Bean Validation annotations; the rules that
 * compare fields or need the cabin (dates, stay length, capacity) are checked in {@code BookingService}
 * and only described here for the OpenAPI document.
 * <p>
 * {@code guests} is an {@code Integer}, not an {@code int}, so a missing or null value is reported by Bean
 * Validation together with every other missing field, instead of stopping JSON parsing at the first one.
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
        @NotNull @Min(1) Integer guests,
        @Schema(description = "At most " + BookingRequest.MAX_GUEST_NAME_LENGTH + " characters", example = "Ama Mensah")
        @NotBlank @Size(max = BookingRequest.MAX_GUEST_NAME_LENGTH,
                message = "must be at most " + BookingRequest.MAX_GUEST_NAME_LENGTH + " characters") String guestName,
        @Schema(description = "At most " + BookingRequest.MAX_PHONE_LENGTH + " characters: digits, spaces and + ( ) - . /, "
                + "starting with + or a digit", example = "+233 24 123 4567")
        @NotBlank @Size(max = BookingRequest.MAX_PHONE_LENGTH,
                message = "must be at most " + BookingRequest.MAX_PHONE_LENGTH + " characters")
        @Pattern(regexp = BookingRequest.PHONE_PATTERN, message = "must contain only digits, spaces and + ( ) - . /")
        String phone) {

    /** Long enough for any real name; stops unbounded strings being stored, copied into history and kept for retries. */
    public static final int MAX_GUEST_NAME_LENGTH = 100;
    /** Room for international formats with spaces and separators, e.g. "+233 (0)24 123-4567". */
    public static final int MAX_PHONE_LENGTH = 30;
    /**
     * A phone number as front desks write it: an optional leading +, then digits with spaces and the usual
     * separators. Letters and other text are rejected, so free text cannot be stored and echoed back.
     */
    public static final String PHONE_PATTERN = "^\\+?[0-9][0-9 ()./-]*$";
}
