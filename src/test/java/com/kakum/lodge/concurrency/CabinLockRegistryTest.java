package com.kakum.lodge.concurrency;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CabinLockRegistryTest {

    private final CabinLockRegistry registry = new CabinLockRegistry();
    private final ExecutorService executor = Executors.newFixedThreadPool(8);

    @AfterEach
    void shutDown() throws InterruptedException {
        executor.shutdownNow();
        assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void returnsTheActionResultAndReleasesTheLock() {
        String result = registry.withCabinLock(1L, () -> {
            assertThat(registry.isLocked(1L)).isTrue();
            return "done";
        });
        assertThat(result).isEqualTo("done");
        assertThat(registry.isLocked(1L)).isFalse();
    }

    @Test
    void releasesEveryLockWhenTheActionThrows() {
        assertThatThrownBy(() -> registry.withCabinLocks(List.of(2L, 1L), () -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class).hasMessage("boom");
        assertThat(registry.isLocked(1L)).isFalse();
        assertThat(registry.isLocked(2L)).isFalse();
    }

    @Test
    void holdsAllRequestedCabinsDuringTheActionAndIgnoresDuplicates() {
        registry.withCabinLocks(List.of(5L, 2L, 5L), () -> {
            assertThat(registry.isLocked(2L)).isTrue();
            assertThat(registry.isLocked(5L)).isTrue();
            return null;
        });
        assertThat(registry.lockCount()).isEqualTo(2);
    }

    @Test
    void neverLetsTwoThreadsIntoTheSameCabinAtOnce() throws Exception {
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            tasks.add(() -> {
                start.await();
                for (int i = 0; i < 500; i++) {
                    registry.withCabinLock(7L, () -> {
                        maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
                        inside.decrementAndGet();
                        return null;
                    });
                }
                return null;
            });
        }
        List<Future<Void>> futures = tasks.stream().map(executor::submit).toList();
        start.countDown();
        for (Future<Void> f : futures) f.get(30, TimeUnit.SECONDS);
        assertThat(maxInside.get()).isEqualTo(1);
    }

    @Test
    void differentCabinsAreHeldAtTheSameTime() throws Exception {
        // Both threads must be inside their critical sections simultaneously to pass the barrier.
        // If cabin locks serialised each other, the barrier would time out.
        CyclicBarrier bothInside = new CyclicBarrier(2);
        Future<?> a = executor.submit(() -> registry.withCabinLock(1L, () -> awaitBarrier(bothInside)));
        Future<?> b = executor.submit(() -> registry.withCabinLock(2L, () -> awaitBarrier(bothInside)));
        a.get(10, TimeUnit.SECONDS);
        b.get(10, TimeUnit.SECONDS);
    }

    @Test
    void oppositeRequestOrdersDoNotDeadlock() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger completed = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            List<Long> order = t % 2 == 0 ? List.of(1L, 2L) : List.of(2L, 1L);
            futures.add(executor.submit(() -> {
                start.await();
                for (int i = 0; i < 1_000; i++) {
                    registry.withCabinLocks(order, completed::incrementAndGet);
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);   // a deadlock would time out here
        assertThat(completed.get()).isEqualTo(8_000);
    }

    private static Object awaitBarrier(CyclicBarrier barrier) {
        try {
            return barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Cabins 1 and 2 were not held concurrently", e);
        }
    }
}
