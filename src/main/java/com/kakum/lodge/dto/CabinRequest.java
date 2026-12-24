package com.kakum.lodge.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/** {@code sleeps} is an {@code Integer} so a missing value is reported together with the other missing fields. */
public record CabinRequest(
        @Schema(description = "At most " + CabinRequest.MAX_NAME_LENGTH + " characters", example = "Treetop")
        @NotBlank @Size(max = CabinRequest.MAX_NAME_LENGTH,
                message = "must be at most " + CabinRequest.MAX_NAME_LENGTH + " characters")
        @Pattern(regexp = BookingRequest.NO_NULL_CHARACTER, message = "must not contain a null character")
        String name,
        @Schema(description = "Maximum number of guests", example = "2")
        @NotNull @Min(1) Integer sleeps,
        @Schema(description = "Price per night, greater than 0, in whole cents: at most 2 decimal places", example = "800.00")
        @NotNull @DecimalMin(value = "0.00", inclusive = false, message = "must be greater than 0")
        @Digits(integer = 7, fraction = 2, message = "must have at most 2 decimal places and 7 whole digits")
        BigDecimal nightlyRate) {

    public static final int MAX_NAME_LENGTH = 100;
}
