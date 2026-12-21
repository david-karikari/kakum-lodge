package com.kakum.lodge.repository;

import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.support.ConcurrentRunner;
import com.kakum.lodge.support.ConcurrentRunner.Outcome;
import com.kakum.lodge.support.DatabaseTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Starts from the seed: bookings 1 (cabin 2) and 2 (cabin 1); cabin 3 has none. */
@DatabaseTest
class BookingRepositoryTest {

    @Autowired
    private BookingRepository repository;

    private static Booking booking(Long id, long cabinId, String checkIn, String checkOut) {
        return new Booking(id, cabinId, LocalDate.parse(checkIn), LocalDate.parse(checkOut), 1,
                "Ama", "0200000000", new BigDecimal("1300.00"));
    }

    @Test
    void savingANewBookingAssignsTheNextIdAndStoresEveryField() {
        Booking saved = repository.save(booking(null, 3, "2027-02-01", "2027-02-03"));

        assertThat(saved.getId()).isEqualTo(3L);
        assertThat(repository.findById(3L)).contains(saved);
    }

    @Test
    void findByCabinIdReturnsOnlyThatCabinsBookingsInIdOrder() {
        Booking a = repository.save(booking(null, 3, "2027-02-01", "2027-02-03"));
        repository.save(booking(null, 1, "2027-02-01", "2027-02-03"));
        Booking c = repository.save(booking(null, 3, "2027-02-05", "2027-02-07"));

        assertThat(repository.findByCabinId(3L)).extracting(Booking::getId).containsExactly(a.getId(), c.getId());
        assertThat(repository.findByCabinId(9L)).isEmpty();
        assertThat(repository.findAll()).extracting(Booking::getId).containsExactly(1L, 2L, 3L, 4L, 5L);
    }

    @Test
    void savingAnExistingBookingUpdatesItIncludingAMoveToAnotherCabin() {
        Booking saved = repository.save(booking(null, 1, "2027-02-01", "2027-02-03"));

        repository.save(booking(saved.getId(), 3, "2027-02-01", "2027-02-04"));

        assertThat(repository.findByCabinId(1L)).extracting(Booking::getId).doesNotContain(saved.getId());
        assertThat(repository.findById(saved.getId()).orElseThrow().getCheckOut()).hasToString("2027-02-04");
        assertThat(repository.findByCabinId(3L)).extracting(Booking::getId).containsExactly(saved.getId());
    }

    @Test
    void deletingABookingRemovesIt() {
        repository.deleteById(1L);

        assertThat(repository.findById(1L)).isEmpty();
        assertThat(repository.findByCabinId(2L)).isEmpty();
    }

    @Test
    void theDatabaseRefusesOverlappingStaysInOneCabinEvenWithoutTheServiceCheck() {
        // Seed booking 1: cabin 2, 2026-12-20 .. 2026-12-23
        assertThatThrownBy(() -> repository.save(booking(null, 2, "2026-12-22", "2026-12-24")))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("Cabin 2 is already booked");
        assertThatThrownBy(() -> repository.save(booking(2L, 2, "2026-12-19", "2026-12-21")))
                .isInstanceOf(ConflictException.class);

        assertThat(repository.findByCabinId(2L)).hasSize(1);
    }

    @Test
    void theDatabaseAllowsBackToBackStaysAndTheSameNightsInAnotherCabin() {
        repository.save(booking(null, 2, "2026-12-17", "2026-12-20"));
        repository.save(booking(null, 2, "2026-12-23", "2026-12-26"));
        repository.save(booking(null, 3, "2026-12-20", "2026-12-23"));

        assertThat(repository.findByCabinId(2L)).hasSize(3);
    }

    @Test
    void concurrentCreatesGetUniqueIdsAndAllAreStored() throws Exception {
        List<Callable<Booking>> creates = IntStream.range(0, 50)
                .mapToObj(i -> (Callable<Booking>) () -> repository.save(
                        booking(null, 3, LocalDate.of(2028, 1, 1).plusDays(2L * i).toString(),
                                LocalDate.of(2028, 1, 1).plusDays(2L * i + 1).toString())))
                .toList();

        List<Outcome<Booking>> outcomes = ConcurrentRunner.runTogether(creates);

        assertThat(outcomes).allMatch(Outcome::succeeded);
        assertThat(outcomes).extracting(o -> o.value().getId()).doesNotHaveDuplicates();
        assertThat(repository.findByCabinId(3L)).hasSize(50);
    }
}
