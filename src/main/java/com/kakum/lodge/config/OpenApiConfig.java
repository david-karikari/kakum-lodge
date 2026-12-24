package com.kakum.lodge.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;
import java.util.Set;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI lodgeOpenApi() {
        return new OpenAPI().info(new Info()
                .title("Kakum Lodge Cabins API")
                .version("1.2.0")
                .description("""
                        Front-desk API for cabins and bookings. Data is stored in PostgreSQL.

                        * **Versioning:** every endpoint is under `/api/v1`. An incompatible change will get a new \
                        prefix (`/api/v2`) while `/api/v1` keeps working.
                        * Stays are half-open `[checkIn, checkOut)`: back-to-back stays are allowed, \
                        overlapping stays in the same cabin are rejected with 409. A stay may be at most 365 nights.
                        * `POST /api/v1/bookings` accepts an optional `Idempotency-Key` header. A retry with the same key \
                        and body replays the original 201 response (header `Idempotent-Replayed: true`); the same key \
                        with a different body is 409. Keys are stored in the database for `lodge.idempotency.ttl` \
                        (default 24 hours), so replay also works after a restart and across instances.
                        * Bookings carry the price agreed at booking time (`totalPrice`); later cabin rate changes do \
                        not alter it.
                        * `GET /api/v1/bookings/{id}/history` returns every change to a booking, including cancellation.
                        * A request that loses a database lock race is rejected with 409 and can be retried.
                        * Errors use the `ApiError` body."""));
    }

    /**
     * Documents {@code before} and {@code after} as a booking or null. The {@code nullable} annotation would generate
     * a schema that must be both at once, which no response can match.
     */
    @Bean
    public OpenApiCustomizer nullableHistorySnapshots() {
        return openApi -> {
            @SuppressWarnings("unchecked")
            Map<String, Schema> event = openApi.getComponents().getSchemas().get("BookingEventResponse").getProperties();
            event.replaceAll((name, schema) -> name.equals("before") || name.equals("after") ? orNull(schema) : schema);
        };
    }

    private static Schema<?> orNull(Schema<?> reference) {
        return new JsonSchema()
                .description(reference.getDescription())
                .addAnyOfItem(new JsonSchema().$ref(reference.get$ref()))
                .addAnyOfItem(new JsonSchema().types(Set.of("null")));
    }
}
