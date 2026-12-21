package com.kakum.lodge.repository;

import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.support.ConcurrentRunner;
import com.kakum.lodge.support.ConcurrentRunner.Outcome;
import com.kakum.lodge.support.DatabaseTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Starts from the seed: cabins 1, 2 and 3. */
@DatabaseTest
class CabinRepositoryTest {

    @Autowired
    private CabinRepository repository;

    @Test
    void savingANewCabinAssignsTheNextIdAndKeepsTheRateExactly() {
        Cabin saved = repository.save(new Cabin(null, "Treetop", 3, new BigDecimal("780.50")));

        assertThat(saved.getId()).isEqualTo(4L);
        assertThat(repository.findById(4L).orElseThrow().getNightlyRate()).isEqualTo(new BigDecimal("780.50"));
        assertThat(repository.findAll()).extracting(Cabin::getId).containsExactly(1L, 2L, 3L, 4L);
    }

    @Test
    void savingAnExistingCabinUpdatesItAndDeletingRemovesIt() {
        repository.save(new Cabin(3L, "Forest Lodge", 5, new BigDecimal("1100.00")));
        assertThat(repository.findById(3L).orElseThrow().getName()).isEqualTo("Forest Lodge");

        repository.deleteById(3L);
        assertThat(repository.existsById(3L)).isFalse();
        assertThat(repository.findById(3L)).isEmpty();
    }

    @Test
    void concurrentCreatesGetUniqueIdsAndAllAreStored() throws Exception {
        List<Callable<Cabin>> creates = IntStream.range(0, 50)
                .mapToObj(i -> (Callable<Cabin>) () -> repository.save(new Cabin(null, "C" + i, 2, new BigDecimal("100.00"))))
                .toList();

        List<Outcome<Cabin>> outcomes = ConcurrentRunner.runTogether(creates);

        assertThat(outcomes).allMatch(Outcome::succeeded);
        assertThat(outcomes).extracting(o -> o.value().getId()).doesNotHaveDuplicates();
        assertThat(repository.findAll()).hasSize(3 + 50);
    }
}
