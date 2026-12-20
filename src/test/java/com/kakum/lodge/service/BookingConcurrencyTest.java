package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.dto.CabinRequest;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.support.ConcurrentRunner.Outcome;
import com.kakum.lodge.support.ServiceFixture;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import static com.kakum.lodge.model.BookingEventType.CANCELLED;
import static com.kakum.lodge.model.BookingEventType.CREATED;
import static com.kakum.lodge.model.BookingEventType.UPDATED;
import static com.kakum.lodge.support.ConcurrentRunner.runTogether;
import static com.kakum.lodge.support.ServiceFixture.request;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Races real service code on many threads. Each test repeats its race for many rounds on fresh state,
 * because one passing round proves little. Assertions are on final repository state.
 */
class BookingConcurrencyTest {

    private static final int ROUNDS = 100;
    private static final int THREADS = 16;

    @Test
    void concurrentOverlappingBookingsForOneCabinLetExactlyOneThrough() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            ServiceFixture fx = new ServiceFixture();
            // Every request overlaps every other: all contain the night of 2027-01-10.
            List<Callable<BookingResponse>> tasks = IntStream.range(0, THREADS)
                    .mapToObj(i -> (Callable<BookingResponse>) () -> fx.bookingService.create(
                            request(3, "2027-01-0" + (1 + i % 9), "2027-01-1" + (1 + i % 9), 1)))
                    .toList();

            List<Outcome<BookingResponse>> outcomes = runTogether(tasks);

            assertThat(outcomes).filteredOn(Outcome::succeeded).as("round %d successes", round).hasSize(1);
            assertThat(outcomes).filteredOn(o -> !o.succeeded())
                    .allSatisfy(o -> assertThat(o.error()).isInstanceOf(ConflictException.class));
            assertThat(fx.bookings.findByCabinId(3L)).as("round %d stored", round).hasSize(1);
            assertNoOverlapsInAnyCabin(fx);
        }
    }

    @Test
    void concurrentNonOverlappingBookingsAllSucceed() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            ServiceFixture fx = new ServiceFixture();
            // Back-to-back one-night stays in cabin 3 plus stays in cabin 1: no two overlap.
            List<Callable<BookingResponse>> tasks = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                String in = "2027-02-" + String.format("%02d", i + 1);
                String out = "2027-02-" + String.format("%02d", i + 2);
                long cabin = i % 2 == 0 ? 3 : 1;
                tasks.add(() -> fx.bookingService.create(request(cabin, in, out, 1)));
            }

            assertThat(runTogether(tasks)).allMatch(Outcome::succeeded);
            assertThat(fx.bookings.findAll()).hasSize(2 + THREADS);
            assertNoOverlapsInAnyCabin(fx);
        }
    }

    @Test
    void concurrentRequestsWithTheSameIdempotencyKeyCreateOneBookingAndOneEvent() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            ServiceFixture fx = new ServiceFixture();
            BookingRequest r = request(3, "2027-03-01", "2027-03-04", 2);
            List<Callable<BookingCreation>> tasks = IntStream.range(0, THREADS)
                    .mapToObj(i -> (Callable<BookingCreation>) () -> fx.bookingService.create(r, "same-key"))
                    .toList();

            List<Outcome<BookingCreation>> outcomes = runTogether(tasks);

            assertThat(outcomes).allMatch(Outcome::succeeded);
            assertThat(outcomes).filteredOn(o -> !o.value().replayed()).hasSize(1);
            assertThat(outcomes).extracting(o -> o.value().booking().id()).containsOnly(3L);
            assertThat(fx.bookings.findByCabinId(3L)).hasSize(1);
            assertThat(fx.history.findByBookingId(3L)).extracting(BookingEvent::type).containsExactly(CREATED);
        }
    }

    @Test
    void twoBookingsMovedOntoTheSameNightsOfAnotherCabinOnlyOneWins() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            ServiceFixture fx = new ServiceFixture();
            // Booking 1 lives in cabin 2, booking 2 in cabin 1. Both try to move to cabin 3, same nights.
            List<Callable<BookingResponse>> tasks = List.of(
                    () -> fx.bookingService.update(1L, request(3, "2027-04-01", "2027-04-03", 2)),
                    () -> fx.bookingService.update(2L, request(3, "2027-04-02", "2027-04-04", 2)));

            List<Outcome<BookingResponse>> outcomes = runTogether(tasks);

            assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
            assertThat(outcomes).filteredOn(o -> !o.succeeded())
                    .allSatisfy(o -> assertThat(o.error()).isInstanceOf(ConflictException.class));
            assertThat(fx.bookings.findByCabinId(3L)).hasSize(1);
            assertThat(fx.bookings.findAll()).hasSize(2);   // the loser stayed where it was
            assertNoOverlapsInAnyCabin(fx);
        }
    }

    @Test
    void oppositeCabinMovesDoNotDeadlockAndKeepCalendarsConsistent() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            ServiceFixture fx = new ServiceFixture();
            // Booking 1: cabin 2 -> 1, booking 2: cabin 1 -> 2, at the same time. Each needs locks {1, 2}.
            List<Callable<BookingResponse>> tasks = List.of(
                    () -> fx.bookingService.update(1L, request(1, "2027-05-01", "2027-05-03", 2)),
                    () -> fx.bookingService.update(2L, request(2, "2027-05-01", "2027-05-03", 2)));

            List<Outcome<BookingResponse>> outcomes = runTogether(tasks);   // times out if deadlocked

            assertThat(outcomes).allMatch(Outcome::succeeded);
            assertThat(fx.bookings.findById(1L).orElseThrow().getCabinId()).isEqualTo(1L);
            assertThat(fx.bookings.findById(2L).orElseThrow().getCabinId()).isEqualTo(2L);
            assertNoOverlapsInAnyCabin(fx);
        }
    }

    @Test
    void cancellationRacingWithACabinChangeNeverResurrectsTheBooking() throws Exception {
        int cancelledFirst = 0;
        int updatedFirst = 0;
        for (int round = 0; round < ROUNDS; round++) {
            ServiceFixture fx = new ServiceFixture();
            BookingResponse booking = fx.bookingService.create(request(1, "2027-06-01", "2027-06-03", 2));
            Long id = booking.id();

            List<Callable<Object>> tasks = List.of(
                    () -> { fx.bookingService.delete(id); return "cancelled"; },
                    () -> fx.bookingService.update(id, request(3, "2027-06-01", "2027-06-03", 2)));

            List<Outcome<Object>> outcomes = runTogether(tasks);
            Outcome<Object> cancel = outcomes.get(0);
            Outcome<Object> update = outcomes.get(1);

            assertThat(cancel.succeeded()).as("cancel always succeeds (retrying if the booking moved)").isTrue();
            assertThat(fx.bookings.findById(id)).as("booking must stay cancelled").isEmpty();
            assertThat(fx.bookings.findByCabinId(1L)).extracting(Booking::getId).doesNotContain(id);
            assertThat(fx.bookings.findByCabinId(3L)).isEmpty();

            List<BookingEvent> events = fx.history.findByBookingId(id);
            if (update.succeeded()) {
                updatedFirst++;
                assertThat(events).extracting(BookingEvent::type).containsExactly(CREATED, UPDATED, CANCELLED);
                assertThat(events.get(2).before().getCabinId()).isEqualTo(3L);   // cancelled where it had moved to
            } else {
                cancelledFirst++;
                assertThat(update.error()).isInstanceOf(NotFoundException.class);
                assertThat(events).extracting(BookingEvent::type).containsExactly(CREATED, CANCELLED);
            }
        }
        assertThat(cancelledFirst + updatedFirst).isEqualTo(ROUNDS);
    }

    @Test
    void cabinRateUpdateRacingWithBookingCreationPricesWithOneConsistentRate() throws Exception {
        Set<BigDecimal> validTotals = Set.of(new BigDecimal("1800.00"), new BigDecimal("2000.00"));
        for (int round = 0; round < ROUNDS; round++) {
            ServiceFixture fx = new ServiceFixture();   // cabin 2 (Riverside) starts at 900.00
            List<Callable<Object>> tasks = new ArrayList<>();
            tasks.add(() -> fx.cabinService.update(2L, new CabinRequest("Riverside", 4, new BigDecimal("1000.00"))));
            for (int i = 0; i < 4; i++) {
                String in = "2027-07-" + String.format("%02d", 1 + i * 2);
                String out = "2027-07-" + String.format("%02d", 3 + i * 2);
                tasks.add(() -> fx.bookingService.create(request(2, in, out, 2)));
            }

            List<Outcome<Object>> outcomes = runTogether(tasks);

            assertThat(outcomes).allMatch(Outcome::succeeded);
            assertThat(fx.cabins.findById(2L).orElseThrow().getNightlyRate()).isEqualTo(new BigDecimal("1000.00"));
            List<Booking> created = fx.bookings.findByCabinId(2L).stream().filter(b -> b.getId() > 2).toList();
            assertThat(created).hasSize(4);
            assertThat(created).allSatisfy(b -> assertThat(validTotals).contains(b.getTotalPrice()));
            // A booking made after the update finished must use the new rate.
            BookingResponse after = fx.bookingService.create(request(2, "2027-08-01", "2027-08-03", 2));
            assertThat(after.totalPrice()).isEqualTo(new BigDecimal("2000.00"));
        }
    }

    private static void assertNoOverlapsInAnyCabin(ServiceFixture fx) {
        List<Booking> all = fx.bookings.findAll();
        for (Booking a : all) {
            for (Booking b : all) {
                if (!a.getId().equals(b.getId()) && a.getCabinId().equals(b.getCabinId())) {
                    assertThat(a.overlaps(b.getCheckIn(), b.getCheckOut()))
                            .as("bookings %d and %d overlap in cabin %d", a.getId(), b.getId(), a.getCabinId())
                            .isFalse();
                }
            }
        }
    }
}
