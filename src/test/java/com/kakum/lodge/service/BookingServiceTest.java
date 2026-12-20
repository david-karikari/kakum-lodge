package com.kakum.lodge.service;

import com.kakum.lodge.concurrency.CabinLockRegistry;
import com.kakum.lodge.dto.BookingEventResponse;
import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.dto.CabinRequest;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.model.BookingEventType;
import com.kakum.lodge.repository.BookingHistoryRepository;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.support.ServiceFixture;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static com.kakum.lodge.model.BookingEventType.CANCELLED;
import static com.kakum.lodge.model.BookingEventType.CREATED;
import static com.kakum.lodge.model.BookingEventType.UPDATED;
import static com.kakum.lodge.support.ServiceFixture.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookingServiceTest {

    private final ServiceFixture fx = new ServiceFixture();
    private final BookingService service = fx.bookingService;

    @Nested
    class Overlaps {

        @Test
        void rejectsAStayThatSharesANightWithAnotherBookingOfTheSameCabin() {
            // Seed booking 1: cabin 2, 2026-12-20 .. 2026-12-23
            assertThatThrownBy(() -> service.create(request(2, "2026-12-22", "2026-12-24", 2)))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Cabin 2 is already booked from 2026-12-20 to 2026-12-23")
                    .message().doesNotContain("Efua").doesNotContain("0246677889");
            assertThat(fx.bookings.findByCabinId(2L)).hasSize(1);
        }

        @Test
        void allowsBackToBackStaysOnEitherSide() {
            service.create(request(2, "2026-12-17", "2026-12-20", 2));
            service.create(request(2, "2026-12-23", "2026-12-26", 2));
            assertThat(fx.bookings.findByCabinId(2L)).hasSize(3);
        }

        @Test
        void allowsTheSameDatesInAnotherCabin() {
            service.create(request(3, "2026-12-20", "2026-12-23", 2));
            assertThat(fx.bookings.findByCabinId(3L)).hasSize(1);
        }

        @Test
        void anUpdateDoesNotConflictWithItself() {
            BookingResponse shifted = service.update(1L, request(2, "2026-12-21", "2026-12-24", 2));
            assertThat(shifted.checkIn()).hasToString("2026-12-21");
        }

        @Test
        void anUpdateOntoAnotherBookingIsRejectedAndLeavesTheBookingUnchanged() {
            Booking before = fx.bookings.findById(2L).orElseThrow();

            // Move booking 2 (cabin 1) onto booking 1's cabin and nights.
            assertThatThrownBy(() -> service.update(2L, request(2, "2026-12-21", "2026-12-22", 2)))
                    .isInstanceOf(ConflictException.class);

            assertThat(fx.bookings.findById(2L)).containsSame(before);
            assertThat(fx.history.findByBookingId(2L)).isEmpty();
        }

        @Test
        void cancellingFreesTheNights() {
            service.delete(1L);
            service.create(request(2, "2026-12-20", "2026-12-23", 2));
            assertThat(fx.bookings.findByCabinId(2L)).hasSize(1);
        }
    }

    @Nested
    class Capacity {

        @Test
        void rejectsMoreGuestsThanTheCabinSleeps() {
            assertThatThrownBy(() -> service.create(request(1, "2027-03-01", "2027-03-02", 3)))
                    .isInstanceOf(BadRequestException.class)
                    .satisfies(e -> assertThat(((BadRequestException) e).getFields()).containsKey("guests"));
        }

        @Test
        void acceptsExactlyTheCabinCapacity() {
            assertThat(service.create(request(1, "2027-03-01", "2027-03-02", 2)).guests()).isEqualTo(2);
        }

        @Test
        void aCabinCannotBeShrunkBelowItsLargestBookedPartyAndIsLeftUnchanged() {
            // Seed booking 1 has 3 guests in cabin 2 (sleeps 4).
            assertThatThrownBy(() -> fx.cabinService.update(2L, new CabinRequest("Riverside", 2, new BigDecimal("900.00"))))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Cabin 2 has a booking for 3 guests; sleeps cannot be lower than 3");
            assertThat(fx.cabinService.get(2L).sleeps()).isEqualTo(4);
        }

        @Test
        void aCabinCanBeShrunkDownToItsLargestBookedPartyOrFreelyOnceEmpty() {
            assertThat(fx.cabinService.update(2L, new CabinRequest("Riverside", 3, new BigDecimal("900.00"))).sleeps())
                    .isEqualTo(3);
            service.delete(1L);
            assertThat(fx.cabinService.update(2L, new CabinRequest("Riverside", 1, new BigDecimal("900.00"))).sleeps())
                    .isEqualTo(1);
        }
    }

    @Nested
    class StayLength {

        @Test
        void acceptsExactlyTheMaximumStay() {
            // 2027 is not a leap year: 2027-01-01 .. 2028-01-01 is 365 nights
            assertThat(service.create(request(3, "2027-01-01", "2028-01-01", 2)).nights())
                    .isEqualTo(BookingService.MAX_NIGHTS);
        }

        @Test
        void rejectsALongerStayBeforePricingAndStoresNothing() {
            int before = service.list(null).size();
            assertThatThrownBy(() -> service.create(request(3, "2027-01-01", "2028-01-02", 2)))
                    .isInstanceOf(BadRequestException.class)
                    .satisfies(e -> assertThat(((BadRequestException) e).getFields()).containsKey("checkOut"));
            assertThat(service.list(null)).hasSize(before);
        }

        @Test
        void rejectsAFarFutureTypoWithoutHoldingTheCabinLock() {
            // Before the limit, pricing ~180 years (or millennia) ran under the cabin lock.
            assertThatThrownBy(() -> service.create(request(3, "2027-01-01", "2207-01-01", 2)))
                    .isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> service.create(request(3, "2027-01-01", "+100000-01-01", 2)))
                    .isInstanceOf(BadRequestException.class);
        }

        @Test
        void anUpdateToALongerStayIsRejectedAndLeavesTheBookingUnchanged() {
            BookingResponse before = service.get(2L);
            assertThatThrownBy(() -> service.update(2L, request(1, "2026-12-27", "2028-12-29", 2)))
                    .isInstanceOf(BadRequestException.class);
            assertThat(service.get(2L)).isEqualTo(before);
            assertThat(service.history(2L)).isEmpty();
        }
    }

    @Nested
    class Pricing {

        @Test
        void storesNightsTimesTheCurrentRate() {
            BookingResponse created = service.create(request(3, "2027-01-08", "2027-01-11", 5));
            assertThat(created.nights()).isEqualTo(3);
            assertThat(created.totalPrice()).isEqualTo(new BigDecimal("3600.00"));
        }

        @Test
        void aCabinRateChangeDoesNotAlterExistingBookings() {
            BookingResponse created = service.create(request(3, "2027-01-08", "2027-01-11", 5));
            fx.cabinService.update(3L, new CabinRequest("Forest Family", 6, new BigDecimal("2000.00")));

            assertThat(service.get(created.id()).totalPrice()).isEqualTo(new BigDecimal("3600.00"));
            assertThat(service.get(1L).totalPrice()).isEqualTo(new BigDecimal("2700.00"));
        }

        @Test
        void changingOnlyGuestDetailsKeepsTheAgreedPriceEvenAfterARateChange() {
            fx.cabinService.update(2L, new CabinRequest("Riverside", 4, new BigDecimal("1000.00")));
            BookingRequest sameStay = new BookingRequest(2L, java.time.LocalDate.parse("2026-12-20"),
                    java.time.LocalDate.parse("2026-12-23"), 4, "Efua Mensah", "0240000000");

            assertThat(service.update(1L, sameStay).totalPrice()).isEqualTo(new BigDecimal("2700.00"));
        }

        @Test
        void changingTheDatesRepricesAtTheCurrentRate() {
            fx.cabinService.update(2L, new CabinRequest("Riverside", 4, new BigDecimal("1000.00")));
            BookingResponse updated = service.update(1L, request(2, "2026-12-20", "2026-12-24", 3));
            assertThat(updated.totalPrice()).isEqualTo(new BigDecimal("4000.00"));
        }

        @Test
        void changingTheCabinRepricesAtTheNewCabinsRate() {
            BookingResponse updated = service.update(1L, request(3, "2026-12-20", "2026-12-23", 3));
            assertThat(updated.totalPrice()).isEqualTo(new BigDecimal("3600.00"));
        }
    }

    @Nested
    class History {

        @Test
        void recordsCreateUpdateAndCancelWithSnapshotsAndTimestamps() {
            Instant created = fx.clock.instant();
            BookingResponse booking = service.create(request(3, "2027-01-08", "2027-01-11", 2));
            fx.clock.advance(Duration.ofMinutes(5));
            service.update(booking.id(), request(3, "2027-01-08", "2027-01-12", 3));
            fx.clock.advance(Duration.ofMinutes(5));
            service.delete(booking.id());

            var events = service.history(booking.id());
            assertThat(events).extracting(BookingEventResponse::type).containsExactly(CREATED, UPDATED, CANCELLED);
            assertThat(events).extracting(BookingEventResponse::occurredAt)
                    .containsExactly(created, created.plusSeconds(300), created.plusSeconds(600));
            assertThat(events.get(0).before()).isNull();
            assertThat(events.get(1).before().checkOut()).hasToString("2027-01-11");
            assertThat(events.get(1).after().checkOut()).hasToString("2027-01-12");
            assertThat(events.get(2).before().guests()).isEqualTo(3);
            assertThat(events.get(2).after()).isNull();
        }

        @Test
        void aCancelledBookingIsGoneButKeepsItsHistory() {
            service.delete(2L);
            assertThatThrownBy(() -> service.get(2L)).isInstanceOf(NotFoundException.class);
            assertThat(service.list(null)).extracting(BookingResponse::id).containsExactly(1L);
            assertThat(service.history(2L)).extracting(BookingEventResponse::type).containsExactly(CANCELLED);
        }

        @Test
        void seededBookingsStartWithEmptyHistoryAndUnknownIdsAreNotFound() {
            assertThat(service.history(1L)).isEmpty();
            assertThatThrownBy(() -> service.history(999L)).isInstanceOf(NotFoundException.class);
        }

        @Test
        void failedOperationsRecordNothing() {
            assertThatThrownBy(() -> service.create(request(2, "2026-12-21", "2026-12-22", 1))).isInstanceOf(ConflictException.class);
            assertThatThrownBy(() -> service.update(2L, request(2, "2026-12-21", "2026-12-22", 1))).isInstanceOf(ConflictException.class);
            assertThatThrownBy(() -> service.update(2L, request(1, "2026-12-27", "2026-12-29", 9))).isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> service.delete(999L)).isInstanceOf(NotFoundException.class);

            assertThat(service.history(1L)).isEmpty();
            assertThat(service.history(2L)).isEmpty();
            assertThat(fx.bookings.findAll()).hasSize(2);
        }

        @Test
        void anIdempotentReplayCreatesNoBookingAndNoEvent() {
            BookingRequest r = request(3, "2027-02-01", "2027-02-03", 2);
            BookingCreation first = service.create(r, "key-1");
            BookingCreation replay = service.create(r, "key-1");

            assertThat(replay.replayed()).isTrue();
            assertThat(replay.booking()).isEqualTo(first.booking());
            assertThat(fx.bookings.findAll()).hasSize(3);
            assertThat(service.history(first.booking().id())).hasSize(1);
        }

        @Test
        void ifHistoryCannotBeRecordedTheWriteIsUndoneAndTheErrorPropagates() {
            ServiceFixture failing = new ServiceFixture(new FailingHistoryRepository(UPDATED));
            Booking original = failing.bookings.findById(1L).orElseThrow();

            assertThatThrownBy(() -> failing.bookingService.update(1L, request(2, "2026-12-20", "2026-12-22", 1)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(failing.bookings.findById(1L)).containsSame(original);

            ServiceFixture failingCreate = new ServiceFixture(new FailingHistoryRepository(CREATED));
            assertThatThrownBy(() -> failingCreate.bookingService.create(request(3, "2027-01-08", "2027-01-09", 1)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(failingCreate.bookings.findAll()).hasSize(2);

            ServiceFixture failingCancel = new ServiceFixture(new FailingHistoryRepository(CANCELLED));
            assertThatThrownBy(() -> failingCancel.bookingService.delete(1L)).isInstanceOf(IllegalStateException.class);
            assertThat(failingCancel.bookings.findById(1L)).isPresent();
        }
    }

    @Nested
    class Compensation {

        @Test
        void ifTheUndoAlsoFailsTheOriginalErrorPropagatesWithTheUndoFailureAttached() {
            BookingRepository undeletable = new BookingRepository() {
                @Override
                public void deleteById(Long id) { throw new IllegalStateException("store unavailable"); }
            };
            ServiceFixture failing = new ServiceFixture(undeletable, new FailingHistoryRepository(CREATED),
                    new CabinLockRegistry());

            assertThatThrownBy(() -> failing.bookingService.create(request(3, "2027-01-08", "2027-01-09", 1)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("history unavailable")
                    .satisfies(e -> assertThat(e.getSuppressed()).singleElement()
                            .satisfies(s -> assertThat(s).hasMessage("store unavailable")));
        }
    }

    /** Simulates the history store failing for one event type. */
    private static final class FailingHistoryRepository extends BookingHistoryRepository {
        private final BookingEventType failOn;

        FailingHistoryRepository(BookingEventType failOn) { this.failOn = failOn; }

        @Override
        public BookingEvent append(Long bookingId, BookingEventType type, Instant occurredAt, Booking before, Booking after) {
            if (type == failOn) {
                throw new IllegalStateException("history unavailable");
            }
            return super.append(bookingId, type, occurredAt, before, after);
        }
    }
}
