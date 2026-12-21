package com.kakum.lodge.repository;

import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.model.BookingEventType;
import com.kakum.lodge.support.DatabaseTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.kakum.lodge.model.BookingEventType.CANCELLED;
import static com.kakum.lodge.model.BookingEventType.CREATED;
import static com.kakum.lodge.model.BookingEventType.UPDATED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DatabaseTest
class BookingHistoryRepositoryTest {

    @Autowired
    private BookingHistoryRepository repository;
    private final Instant t0 = Instant.parse("2026-12-20T08:00:00Z");

    private static Booking booking(int guests) {
        return new Booking(7L, 1L, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 3),
                guests, "Ama", "0200000000", new BigDecimal("1300.00"));
    }

    @Test
    void returnsEventsOldestFirstWithIncreasingIds() {
        Booking v1 = booking(1);
        Booking v2 = booking(2);
        repository.append(7L, CREATED, t0, null, v1);
        repository.append(7L, UPDATED, t0.plusSeconds(60), v1, v2);
        repository.append(7L, CANCELLED, t0.plusSeconds(120), v2, null);

        List<BookingEvent> events = repository.findByBookingId(7L);

        assertThat(events).extracting(BookingEvent::type).containsExactly(CREATED, UPDATED, CANCELLED);
        assertThat(events).extracting(BookingEvent::eventId).isSorted().doesNotHaveDuplicates();
        assertThat(events.get(1).before()).isEqualTo(v1);   // snapshots come back exactly as stored
        assertThat(events.get(1).after()).isEqualTo(v2);
        assertThat(events.get(1).after().getTotalPrice()).isEqualTo(new BigDecimal("1300.00"));
        assertThat(events.get(2).after()).isNull();
        assertThat(events.get(0).occurredAt()).isEqualTo(t0);
    }

    @Test
    void returnedHistoryIsImmutableAndUnaffectedByLaterAppends() {
        repository.append(7L, CREATED, t0, null, booking(1));
        List<BookingEvent> snapshot = repository.findByBookingId(7L);

        assertThatThrownBy(() -> snapshot.add(snapshot.getFirst())).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(snapshot::clear).isInstanceOf(UnsupportedOperationException.class);

        repository.append(7L, UPDATED, t0, booking(1), booking(2));
        assertThat(snapshot).hasSize(1);
        assertThat(repository.findByBookingId(7L)).hasSize(2);
    }

    @Test
    void unknownBookingHasAnEmptyImmutableHistory() {
        List<BookingEvent> events = repository.findByBookingId(99L);
        assertThat(events).isEmpty();
        assertThatThrownBy(() -> events.add(null)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void historiesAreKeptPerBooking() {
        repository.append(1L, CREATED, t0, null, booking(1));
        repository.append(2L, CREATED, t0, null, booking(1));
        assertThat(repository.findByBookingId(1L)).hasSize(1).allMatch(e -> e.bookingId() == 1L);
        assertThat(repository.findByBookingId(2L)).hasSize(1).allMatch(e -> e.bookingId() == 2L);
    }

    @Test
    void concurrentAppendsAreAllKeptInEventIdOrder() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<BookingEvent>> futures = IntStream.range(0, 400)
                    .mapToObj(i -> executor.submit(() -> {
                        start.await();
                        return repository.append(5L, BookingEventType.UPDATED, t0, booking(1), booking(2));
                    }))
                    .toList();
            start.countDown();
            for (Future<BookingEvent> f : futures) f.get(10, TimeUnit.SECONDS);

            List<BookingEvent> events = repository.findByBookingId(5L);
            assertThat(events).hasSize(400);
            assertThat(events).extracting(BookingEvent::eventId).isSorted().doesNotHaveDuplicates();
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void concurrentAppendsToDifferentBookingsGetUniqueIdsAndAreAllKept() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<BookingEvent>> futures = IntStream.range(0, 400)
                    .mapToObj(i -> executor.submit(() -> {
                        start.await();
                        return repository.append((long) (i % 20), BookingEventType.UPDATED, t0, booking(1), booking(2));
                    }))
                    .toList();
            start.countDown();
            for (Future<BookingEvent> f : futures) f.get(10, TimeUnit.SECONDS);

            List<Long> ids = IntStream.range(0, 20)
                    .mapToObj(b -> repository.findByBookingId((long) b))
                    .peek(events -> assertThat(events).extracting(BookingEvent::eventId).isSorted())
                    .flatMap(List::stream)
                    .map(BookingEvent::eventId)
                    .sorted()
                    .toList();
            assertThat(ids).hasSize(400).doesNotHaveDuplicates();
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}
