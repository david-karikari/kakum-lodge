package com.kakum.lodge.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * Rules that compare fields or need the cabin (dates, stay length, capacity) are checked in
 * {@code BookingService}. {@code guests} is an {@code Integer} so a missing value is reported together with
 * the other missing fields.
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
                message = "must be at most " + BookingRequest.MAX_GUEST_NAME_LENGTH + " characters")
        @Pattern(regexp = BookingRequest.NO_NULL_CHARACTER, message = "must not contain a null character")
        String guestName,
        @Schema(description = "At most " + BookingRequest.MAX_PHONE_LENGTH + " characters: digits, spaces and + ( ) - . /, "
                + "starting with + or a digit", example = "+233 24 123 4567")
        @NotBlank @Size(max = BookingRequest.MAX_PHONE_LENGTH,
                message = "must be at most " + BookingRequest.MAX_PHONE_LENGTH + " characters")
        @Pattern(regexp = BookingRequest.PHONE_PATTERN, message = "must contain only digits, spaces and + ( ) - . /")
        String phone) {

    public static final int MAX_GUEST_NAME_LENGTH = 100;
    /** PostgreSQL cannot store a null character in text. */
    public static final String NO_NULL_CHARACTER = "^[^\\u0000]*$";
    /** Fits international formats such as "+233 (0)24 123-4567". */
    public static final int MAX_PHONE_LENGTH = 30;
    /** An optional leading +, then digits with spaces and common separators; no letters or free text. */
    public static final String PHONE_PATTERN = "^\\+?[0-9][0-9 ()./-]*$";
}
