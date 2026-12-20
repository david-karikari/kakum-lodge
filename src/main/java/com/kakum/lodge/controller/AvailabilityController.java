package com.kakum.lodge.controller;

import com.kakum.lodge.dto.CabinAvailabilityResponse;
import com.kakum.lodge.service.AvailabilityService;
import com.kakum.lodge.web.GlobalExceptionHandler.ApiError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping(value = "/api/cabins/available", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Cabins")
public class AvailabilityController {

    private final AvailabilityService service;

    public AvailabilityController(AvailabilityService service) { this.service = service; }

    @GetMapping
    @Operation(operationId = "findAvailableCabins", summary = "Find cabins free for a stay, with a price quote",
            description = "Lists the cabins that have no booking overlapping [checkIn, checkOut) and sleep at least "
                    + "`guests`, cheapest first. Uses the same rules and pricing as creating a booking. Read-only: "
                    + "a listed cabin can still be booked by someone else before you book it (then POST returns 409).")
    @ApiResponse(responseCode = "200", description = "Available cabins (empty if none)")
    @ApiResponse(responseCode = "400", description = "Missing or invalid dates or guests, check-out not after check-in, "
            + "or a stay longer than 365 nights", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public List<CabinAvailabilityResponse> findAvailable(
            @Parameter(description = "First night of the stay", example = "2027-01-08")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkIn,
            @Parameter(description = "Departure day (not a night of the stay)", example = "2027-01-11")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkOut,
            @Parameter(description = "Party size; at least 1", example = "2")
            @RequestParam(defaultValue = "1") int guests) {
        return service.findAvailable(checkIn, checkOut, guests);
    }
}
