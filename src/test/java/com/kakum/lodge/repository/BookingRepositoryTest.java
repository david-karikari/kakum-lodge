package com.kakum.lodge.repository;

import com.kakum.lodge.model.Booking;
import com.kakum.lodge.support.ConcurrentRunner;
import com.kakum.lodge.support.ConcurrentRunner.Outcome;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The per-cabin index stays in step with the store through saves, moves and deletes. */
class BookingRepositoryTest {

    private final BookingRepository repository = new BookingRepository();

    private static Booking booking(Long id, long cabinId) {
        return new Booking(id, cabinId, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 3), 1,
                "Ama", "0200000000", new BigDecimal("1300.00"));
    }

    @Test
    void findByCabinIdReturnsOnlyThatCabinsBookingsInIdOrder() {
        repository.save(booking(null, 1));
        repository.save(booking(null, 2));
        repository.save(booking(null, 1));

        assertThat(repository.findByCabinId(1L)).extracting(Booking::getId).containsExactly(1L, 3L);
        assertThat(repository.findByCabinId(2L)).extracting(Booking::getId).containsExactly(2L);
        assertThat(repository.findByCabinId(9L)).isEmpty();
        assertThat(repository.findAll()).extracting(Booking::getId).containsExactly(1L, 2L, 3L);
    }

    @Test
    void movingABookingToAnotherCabinMovesItInTheIndex() {
        Booking saved = repository.save(booking(null, 1));

        repository.save(booking(saved.getId(), 3));

        assertThat(repository.findByCabinId(1L)).isEmpty();
        assertThat(repository.findByCabinId(3L)).extracting(Booking::getId).containsExactly(saved.getId());
    }

    @Test
    void deletingABookingRemovesItFromTheIndex() {
        Booking saved = repository.save(booking(null, 2));

        repository.deleteById(saved.getId());

        assertThat(repository.findByCabinId(2L)).isEmpty();
        assertThat(repository.findById(saved.getId())).isEmpty();
    }

    @Test
    void concurrentCreatesGetUniqueIdsWithNoGapsAndAllAreStored() throws Exception {
        List<Callable<Booking>> creates = IntStream.range(0, 50)
                .mapToObj(i -> (Callable<Booking>) () -> repository.save(booking(null, i % 3 + 1)))
                .toList();

        List<Outcome<Booking>> outcomes = ConcurrentRunner.runTogether(creates);

        assertThat(outcomes).allMatch(Outcome::succeeded);
        assertThat(outcomes).extracting(o -> o.value().getId())
                .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, 50).boxed().toList());
        assertThat(repository.findAll()).hasSize(50);
        assertThat(IntStream.rangeClosed(1, 3).map(c -> repository.findByCabinId((long) c).size()).sum()).isEqualTo(50);
    }
}
