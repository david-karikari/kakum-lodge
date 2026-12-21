package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Successful creations by {@code Idempotency-Key}, stored with the booking in one transaction so a failed creation
 * leaves no key. Same key and request → replay; same key, different request → 409. A transaction-scoped advisory
 * lock on the key makes concurrent duplicates, on any instance, wait for the first and replay it. Keys expire after
 * {@code lodge.idempotency.ttl}. Lock order: key, then booking, then cabins.
 */
@Component
public class IdempotencyRegistry {

    public static final int MAX_KEY_LENGTH = 255;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Duration ttl;

    public IdempotencyRegistry(JdbcClient jdbc, Clock clock, @Value("${lodge.idempotency.ttl:PT24H}") Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            // A zero or negative TTL would silently disable replay, so a retry could book twice.
            throw new IllegalArgumentException("lodge.idempotency.ttl must be positive, was " + ttl);
        }
        this.jdbc = jdbc;
        this.clock = clock;
        this.ttl = ttl;
    }

    public static void validateKey(String key) {
        if (key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new BadRequestException("Invalid Idempotency-Key header",
                    Map.of("Idempotency-Key", "must be 1-" + MAX_KEY_LENGTH + " characters and not blank"));
        }
    }

    /** Joins the caller's transaction; if {@code creator} throws, nothing is stored. */
    @Transactional
    public BookingCreation createOnce(String key, BookingRequest request, Supplier<BookingResponse> creator) {
        validateKey(key);
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(?))").param(key).query((rs, row) -> 1).single();

        Instant now = clock.instant();
        jdbc.sql("DELETE FROM idempotency_key WHERE stored_at <= ?").param(utc(now.minus(ttl))).update();

        Optional<StoredCreation> existing = jdbc.sql("SELECT request, response FROM idempotency_key WHERE idempotency_key = ?")
                .param(key)
                .query((rs, row) -> new StoredCreation(
                        JSON.readValue(rs.getString("request"), BookingRequest.class),
                        JSON.readValue(rs.getString("response"), BookingResponse.class)))
                .optional();
        if (existing.isPresent()) {
            if (!existing.get().request().equals(request)) {
                throw new ConflictException("Idempotency-Key has already been used with a different request");
            }
            return new BookingCreation(existing.get().response(), true);
        }

        BookingResponse created = creator.get();
        jdbc.sql("""
                        INSERT INTO idempotency_key (idempotency_key, request, response, stored_at)
                        VALUES (?, CAST(? AS jsonb), CAST(? AS jsonb), ?)""")
                .params(key, JSON.writeValueAsString(request), JSON.writeValueAsString(created), utc(now))
                .update();
        return new BookingCreation(created, false);
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record StoredCreation(BookingRequest request, BookingResponse response) {
    }
}
