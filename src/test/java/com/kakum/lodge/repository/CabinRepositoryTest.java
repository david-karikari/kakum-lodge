package com.kakum.lodge.repository;

import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.support.ConcurrentRunner;
import com.kakum.lodge.support.ConcurrentRunner.Outcome;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

class CabinRepositoryTest {

    private final CabinRepository repository = new CabinRepository();

    @Test
    void startsEmptyBecauseSeedDataIsLoadedSeparately() {
        assertThat(repository.findAll()).isEmpty();
    }

    @Test
    void concurrentCreatesGetUniqueIdsWithNoGapsAndAllAreStored() throws Exception {
        List<Callable<Cabin>> creates = IntStream.range(0, 50)
                .mapToObj(i -> (Callable<Cabin>) () -> repository.save(new Cabin(null, "C" + i, 2, new BigDecimal("100.00"))))
                .toList();

        List<Outcome<Cabin>> outcomes = ConcurrentRunner.runTogether(creates);

        assertThat(outcomes).allMatch(Outcome::succeeded);
        assertThat(outcomes).extracting(o -> o.value().getId())
                .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, 50).boxed().toList());
        assertThat(repository.findAll()).extracting(Cabin::getId)
                .containsExactlyElementsOf(LongStream.rangeClosed(1, 50).boxed().toList());
    }
}
