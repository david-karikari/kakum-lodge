package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Remembers successful booking creations by {@code Idempotency-Key} so a retried request gets the
 * original response instead of creating a second booking.
 * <ul>
 *   <li>A key is stored only after the booking was created successfully; failures store nothing.</li>
 *   <li>Same key, equal request (record equality) → the stored response is replayed.</li>
 *   <li>Same key, different request → 409.</li>
 *   <li>Requests with the same key are serialised by a per-key lock, so concurrent duplicates wait for
 *       the first one and then replay it. Locks are striped (a fixed array chosen by the key's hash):
 *       the same key always maps to the same lock and memory stays bounded. Unrelated keys that share
 *       a stripe merely wait for each other briefly.</li>
 *   <li>Entries expire after the configured TTL (default 24 hours), measured with the injected {@link Clock}.</li>
 * </ul>
 * Lock order is always idempotency stripe → cabin lock(s); nothing takes them the other way round.
 * <p>
 * Limitation: in memory only. Keys are lost on restart and are not shared between application instances.
 */
@Component
public class IdempotencyRegistry {

    public static final int MAX_KEY_LENGTH = 255;
    private static final int STRIPES = 64;

    private final Map<String, StoredCreation> completed = new ConcurrentHashMap<>();
    private final ReentrantLock[] stripes = new ReentrantLock[STRIPES];
    private final Clock clock;
    private final Duration ttl;

    public IdempotencyRegistry(Clock clock, @Value("${lodge.idempotency.ttl:PT24H}") Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            // A zero or negative TTL would silently disable replay, so a retry could book twice.
            throw new IllegalArgumentException("lodge.idempotency.ttl must be positive, was " + ttl);
        }
        this.clock = clock;
        this.ttl = ttl;
        for (int i = 0; i < STRIPES; i++) {
            stripes[i] = new ReentrantLock();
        }
    }

    /** Rejects blank keys and keys longer than {@value #MAX_KEY_LENGTH} characters with a 400. */
    public static void validateKey(String key) {
        if (key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new BadRequestException("Invalid Idempotency-Key header",
                    Map.of("Idempotency-Key", "must be 1-" + MAX_KEY_LENGTH + " characters and not blank"));
        }
    }

    /**
     * Replays the stored response for {@code key}, or runs {@code creator} and stores its result.
     * If {@code creator} throws, nothing is stored and the exception propagates.
     */
    public BookingCreation createOnce(String key, BookingRequest request, Supplier<BookingResponse> creator) {
        validateKey(key);
        ReentrantLock lock = stripeFor(key);
        lock.lock();
        try {
            evictExpired();
            StoredCreation existing = completed.get(key);
            if (existing != null) {
                if (!existing.request().equals(request)) {
                    throw new ConflictException("Idempotency-Key has already been used with a different request");
                }
                return new BookingCreation(existing.response(), true);
            }
            BookingResponse created = creator.get();
            completed.put(key, new StoredCreation(request, created, clock.instant()));
            return new BookingCreation(created, false);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Drops expired entries. Only expired entries are removed (by key and value), and an expired entry
     * means the same as no entry, so this is safe even for keys whose stripe this thread does not hold.
     */
    private void evictExpired() {
        Instant cutoff = clock.instant().minus(ttl);
        completed.entrySet().removeIf(entry -> !entry.getValue().storedAt().isAfter(cutoff));
    }

    private ReentrantLock stripeFor(String key) {
        return stripes[Math.floorMod(key.hashCode(), STRIPES)];
    }

    /** Visible for tests. */
    int size() {
        return completed.size();
    }

    private record StoredCreation(BookingRequest request, BookingResponse response, Instant storedAt) {
    }
}
