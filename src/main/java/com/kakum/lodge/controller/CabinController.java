package com.kakum.lodge.controller;

import com.kakum.lodge.dto.CabinRequest;
import com.kakum.lodge.dto.CabinResponse;
import com.kakum.lodge.service.CabinService;
import com.kakum.lodge.web.GlobalExceptionHandler.ApiError;
import io.swagger.v3.oas.annotations.Operation;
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
@RequestMapping(value = "/api/cabins", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Cabins")
public class CabinController {

    private final CabinService service;

    public CabinController(CabinService service) { this.service = service; }

    @GetMapping
    @Operation(operationId = "listCabins", summary = "List the cabins")
    @ApiResponse(responseCode = "200", description = "Cabins sorted by id")
    public List<CabinResponse> list() { return service.list(); }

    @GetMapping("/{id}")
    @Operation(operationId = "getCabin", summary = "Fetch one cabin")
    @ApiResponse(responseCode = "200", description = "The cabin")
    @ApiResponse(responseCode = "400", description = "id is not a number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "Cabin not found", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public CabinResponse get(@PathVariable Long id) { return service.get(id); }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createCabin", summary = "Add a cabin")
    @ApiResponse(responseCode = "201", description = "Cabin created",
            headers = @Header(name = "Location", description = "URI of the cabin", schema = @Schema(type = "string", format = "uri")))
    @ApiResponse(responseCode = "400", description = "Invalid body", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<CabinResponse> create(@Valid @RequestBody CabinRequest request) {
        CabinResponse created = service.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateCabin", summary = "Change a cabin",
            description = "A new nightly rate applies to future bookings only; existing bookings keep their agreed price. "
                    + "sleeps cannot be lowered below the guests of an existing booking (409).")
    @ApiResponse(responseCode = "200", description = "The updated cabin")
    @ApiResponse(responseCode = "400", description = "Invalid body, id not a number, or malformed JSON", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "Cabin not found", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "sleeps is lower than the guests of an existing booking", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public CabinResponse update(@PathVariable Long id, @Valid @RequestBody CabinRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    @Operation(operationId = "deleteCabin", summary = "Remove a cabin")
    @ApiResponse(responseCode = "204", description = "Removed")
    @ApiResponse(responseCode = "400", description = "id is not a number", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "Cabin not found", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "The cabin still has active bookings", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
