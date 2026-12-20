package com.kakum.lodge.controller;

import com.kakum.lodge.dto.BookingEventResponse;
import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.service.BookingCreation;
import com.kakum.lodge.service.BookingService;
import com.kakum.lodge.web.GlobalExceptionHandler.ApiError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping(value = "/api/bookings", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Bookings")
public class BookingController {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    public static final String IDEMPOTENT_REPLAYED_HEADER = "Idempotent-Replayed";

    private final BookingService service;

    public BookingController(BookingService service) { this.service = service; }

    @GetMapping
    @Operation(operationId = "listBookings", summary = "List active bookings, optionally for one cabin")
    @ApiResponse(responseCode = "200", description = "Active bookings sorted by id (cancelled bookings are excluded)")
    @ApiResponse(responseCode = "400", description = "cabinId is not a number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public List<BookingResponse> list(@RequestParam(required = false) Long cabinId) {
        return service.list(cabinId);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getBooking", summary = "Fetch one active booking")
    @ApiResponse(responseCode = "200", description = "The booking")
    @ApiResponse(responseCode = "400", description = "id is not a number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "No active booking with this id (never existed or cancelled)", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public BookingResponse get(@PathVariable Long id) { return service.get(id); }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createBooking", summary = "Make a booking",
            description = "Prices the stay at the cabin's current nightly rate. Send an Idempotency-Key to make retries safe.")
    @ApiResponse(responseCode = "201", description = "Booking created, or replayed for a repeated Idempotency-Key",
            headers = {
                    @Header(name = "Location", description = "URI of the booking", schema = @Schema(type = "string", format = "uri")),
                    @Header(name = IDEMPOTENT_REPLAYED_HEADER, description = "Present with value true when this is a replay of an earlier response; nothing new was created",
                            schema = @Schema(type = "string", allowableValues = "true"))
            })
    @ApiResponse(responseCode = "400", description = "Invalid body, check-out not after check-in, stay longer than 365 nights, too many guests, malformed JSON, or invalid Idempotency-Key", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "Cabin not found", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "The cabin is already booked for some of these nights, or the Idempotency-Key was used with a different request", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<BookingResponse> create(
            @Valid @RequestBody BookingRequest request,
            @Parameter(description = "Optional client-generated key (1-255 characters, e.g. a UUID). Retries with the same key and body "
                    + "replay the original response for the configured time (lodge.idempotency.ttl, default 24 hours). "
                    + "Keys are global, not per client (there is no authentication), so generate a new random UUID for each booking "
                    + "attempt and reuse it only for retries of that attempt. "
                    + "Kept in memory: lost on restart, not shared between instances.")
            @RequestHeader(name = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey) {
        BookingCreation creation = service.create(request, idempotencyKey);
        BookingResponse booking = creation.booking();
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(booking.id()).toUri();
        ResponseEntity.BodyBuilder response = ResponseEntity.created(location);
        if (creation.replayed()) {
            response.header(IDEMPOTENT_REPLAYED_HEADER, "true");
        }
        return response.body(booking);
    }

    @GetMapping("/{id}/history")
    @Operation(operationId = "getBookingHistory", summary = "Every change to a booking, oldest first",
            description = "Available for cancelled bookings too. Bookings that have not changed since start-up (the seeded ones) return an empty list.")
    @ApiResponse(responseCode = "200", description = "History events")
    @ApiResponse(responseCode = "400", description = "id is not a number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "No booking with this id has ever existed", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public List<BookingEventResponse> history(@PathVariable Long id) { return service.history(id); }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateBooking", summary = "Change a booking",
            description = "Re-priced at the current rate only if the cabin or dates change; otherwise the agreed price is kept.")
    @ApiResponse(responseCode = "200", description = "The updated booking")
    @ApiResponse(responseCode = "400", description = "Invalid body, id not a number, check-out not after check-in, stay longer than 365 nights, too many guests, or malformed JSON", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "Booking or cabin not found", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Another booking already has some of these nights, or the booking kept being moved by concurrent requests (retry); the booking is left unchanged", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public BookingResponse update(@PathVariable Long id, @Valid @RequestBody BookingRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    @Operation(operationId = "cancelBooking", summary = "Cancel a booking",
            description = "Frees its nights and removes it from the active bookings; its history is kept.")
    @ApiResponse(responseCode = "204", description = "Cancelled")
    @ApiResponse(responseCode = "400", description = "id is not a number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "No active booking with this id", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "The booking kept being moved by concurrent requests; nothing was cancelled, retry", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
