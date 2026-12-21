package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.support.DatabaseTest;
import com.kakum.lodge.support.MutableClock;
import com.kakum.lodge.support.ServiceFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The registry against the {@code idempotency_key} table; the creator stands in for booking creation. */
@DatabaseTest
class IdempotencyRegistryTest {

    private static final Duration TTL = Duration.ofHours(24);   // lodge.idempotency.ttl in the test settings

    @Autowired
    private ServiceFixture fx;
    @Autowired
    private IdempotencyRegistry registry;
    private MutableClock clock;
    private final AtomicInteger creations = new AtomicInteger();

    @BeforeEach
    void useTheTestClock() {
        clock = fx.clock;
    }

    private int size() {
        return fx.jdbc.sql("SELECT count(*) FROM idempotency_key").query(Integer.class).single();
    }

    private final BookingRequest request = new BookingRequest(3L,
            LocalDate.of(2027, 1, 8), LocalDate.of(2027, 1, 11), 5, "Nana Asante", "0277001122");

    private final Supplier<BookingResponse> creator = () -> {
        long id = 100 + creations.incrementAndGet();
        return new BookingResponse(id, 3L, request.checkIn(), request.checkOut(), 5,
                "Nana Asante", "0277001122", 3, new BigDecimal("3600.00"));
    };

    @Test
    void firstRequestCreatesAndSameRequestReplaysTheStoredResponse() {
        BookingCreation first = registry.createOnce("key-1", request, creator);
        BookingCreation second = registry.createOnce("key-1", request, creator);

        assertThat(first.replayed()).isFalse();
        assertThat(second.replayed()).isTrue();
        assertThat(second.booking()).isEqualTo(first.booking());
        assertThat(creations).hasValue(1);
    }

    @Test
    void equalityIsByRecordValueNotByInstance() {
        registry.createOnce("key-1", request, creator);
        BookingRequest sameValues = new BookingRequest(3L,
                LocalDate.of(2027, 1, 8), LocalDate.of(2027, 1, 11), 5, "Nana Asante", "0277001122");

        assertThat(registry.createOnce("key-1", sameValues, creator).replayed()).isTrue();
        assertThat(creations).hasValue(1);
    }

    @Test
    void sameKeyWithADifferentRequestIsAConflictAndCreatesNothing() {
        registry.createOnce("key-1", request, creator);
        BookingRequest different = new BookingRequest(3L,
                LocalDate.of(2027, 1, 8), LocalDate.of(2027, 1, 11), 4, "Nana Asante", "0277001122");

        assertThatThrownBy(() -> registry.createOnce("key-1", different, creator))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("different request");
        assertThat(creations).hasValue(1);
    }

    @Test
    void differentKeysAreIndependent() {
        registry.createOnce("key-1", request, creator);
        assertThat(registry.createOnce("key-2", request, creator).replayed()).isFalse();
        assertThat(creations).hasValue(2);
    }

    @Test
    void aFailedCreationStoresNothingSoTheKeyCanBeRetried() {
        assertThatThrownBy(() -> registry.createOnce("key-1", request, () -> {
            throw new NotFoundException("Cabin 3 not found");
        })).isInstanceOf(NotFoundException.class);

        assertThat(size()).isZero();
        BookingCreation retry = registry.createOnce("key-1", request, creator);
        assertThat(retry.replayed()).isFalse();
        assertThat(creations).hasValue(1);
    }

    @Test
    void keysAreReplayedUntilTheTtlAndForgottenAfterIt() {
        registry.createOnce("key-1", request, creator);

        clock.advance(TTL.minusSeconds(1));
        assertThat(registry.createOnce("key-1", request, creator).replayed()).isTrue();

        clock.advance(Duration.ofSeconds(1));
        BookingCreation afterExpiry = registry.createOnce("key-1", request, creator);
        assertThat(afterExpiry.replayed()).isFalse();
        assertThat(creations).hasValue(2);
    }

    @Test
    void expiredEntriesAreEvicted() {
        registry.createOnce("old-1", request, creator);
        registry.createOnce("old-2", request, creator);
        clock.advance(TTL);
        registry.createOnce("new", request, creator);

        assertThat(size()).isEqualTo(1);
    }

    @Test
    void refusesANonPositiveTtlBecauseItWouldSilentlyDisableReplay() {
        assertThatThrownBy(() -> new IdempotencyRegistry(fx.jdbc, clock, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IdempotencyRegistry(fx.jdbc, clock, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IdempotencyRegistry(fx.jdbc, clock, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsBlankAndOverlongKeysButAcceptsTheMaximumLength() {
        assertThatThrownBy(() -> IdempotencyRegistry.validateKey(" "))
                .isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((BadRequestException) e).getFields()).containsKey("Idempotency-Key"));
        assertThatThrownBy(() -> IdempotencyRegistry.validateKey("")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> IdempotencyRegistry.validateKey("k".repeat(256))).isInstanceOf(BadRequestException.class);

        IdempotencyRegistry.validateKey("k".repeat(255));
        assertThat(registry.createOnce("k".repeat(255), request, creator).replayed()).isFalse();
    }

    @Test
    void keysSurviveARestartBecauseTheyAreStoredInTheDatabase() {
        registry.createOnce("key-1", request, creator);
        IdempotencyRegistry afterRestart = new IdempotencyRegistry(fx.jdbc, clock, TTL);

        BookingCreation replay = fx.newTransaction.execute(status -> afterRestart.createOnce("key-1", request, creator));

        assertThat(replay.replayed()).isTrue();
        assertThat(creations).hasValue(1);
    }

    @Test
    void concurrentRequestsWithTheSameKeyCreateExactlyOnce() throws Exception {
        int threads = 16;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 50; round++) {
                String key = "concurrent-" + round;
                CountDownLatch start = new CountDownLatch(1);
                List<Future<BookingCreation>> futures = new ArrayList<>();
                int before = creations.get();
                for (int t = 0; t < threads; t++) {
                    futures.add(executor.submit(() -> {
                        start.await();
                        return registry.createOnce(key, request, creator);
                    }));
                }
                start.countDown();
                List<BookingCreation> results = new ArrayList<>();
                for (Future<BookingCreation> f : futures) results.add(f.get(10, TimeUnit.SECONDS));

                assertThat(creations.get() - before).as("round %d creations", round).isEqualTo(1);
                assertThat(results).extracting(BookingCreation::booking).containsOnly(results.getFirst().booking());
                assertThat(results).filteredOn(c -> !c.replayed()).hasSize(1);
            }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}
