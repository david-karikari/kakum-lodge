package com.kakum.lodge.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

/** A cabin that is free for the requested stay and large enough for the party, with a price quote. */
public record CabinAvailabilityResponse(
        @Schema(description = "Cabin to book", example = "3") Long cabinId,
        @Schema(example = "Forest Family") String name,
        @Schema(description = "Maximum number of guests", example = "6") int sleeps,
        @Schema(description = "Nights in the stay (check-out day not included)", example = "3") int nights,
        @Schema(description = "Quote for the whole stay, priced night by night exactly as a booking would be. "
                + "It becomes the agreed price only when the booking is made.", example = "3600.00")
        BigDecimal totalPrice) {
}
