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
 * Remembers successful booking creations by {@code Idempotency-Key} in PostgreSQL (table
 * {@code idempotency_key}), so a retried request gets the original response instead of creating a second
 * booking, even after a restart or when the retry reaches another application instance.
 * <ul>
 *   <li>A key is stored in the same transaction as the booking it created, so a failed or rolled-back
 *       creation stores nothing and the key can be retried.</li>
 *   <li>Same key, equal request (record equality after reading the stored JSON back) → the stored response
 *       is replayed.</li>
 *   <li>Same key, different request → 409.</li>
 *   <li>Requests with the same key are serialised by a transaction-scoped advisory lock on the key's hash,
 *       so concurrent duplicates, on any instance, wait for the first one and then replay it. Unrelated keys
 *       whose hashes collide merely wait for each other briefly.</li>
 *   <li>Entries expire after the configured TTL (default 24 hours), measured with the injected {@link Clock};
 *       expired rows are deleted on each keyed creation.</li>
 * </ul>
 * Lock order is always idempotency key → booking row → cabin row(s); nothing takes them the other way round.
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

    /** Rejects blank keys and keys longer than {@value #MAX_KEY_LENGTH} characters with a 400. */
    public static void validateKey(String key) {
        if (key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new BadRequestException("Invalid Idempotency-Key header",
                    Map.of("Idempotency-Key", "must be 1-" + MAX_KEY_LENGTH + " characters and not blank"));
        }
    }

    /**
     * Replays the stored response for {@code key}, or runs {@code creator} and stores its result, all in one
     * transaction (joining the caller's, if any). If {@code creator} throws, the transaction rolls back, nothing
     * is stored and the exception propagates.
     */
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
