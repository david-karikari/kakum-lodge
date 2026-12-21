package com.kakum.lodge.config;

import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import com.kakum.lodge.service.BookingPriceCalculator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Loads the demo cabins and bookings from {@value #RESOURCE} on the classpath at start-up, so seed values
 * live in a data file rather than in the code. Cabins are stored first, then the bookings, each priced with
 * the real {@link BookingPriceCalculator} so seed prices follow the same rule as any other booking.
 * <p>
 * What happens at start-up depends on {@code lodge.seed.mode}:
 * <ul>
 *   <li>{@link Mode#IF_EMPTY} (default): loads the seed only if there are no cabins, so a restart keeps
 *       whatever is in the database.</li>
 *   <li>{@link Mode#RESET}: deletes all data, restarts the ids and loads the seed (cabins 1, 2, 3, bookings
 *       1, 2). The tests use this on their own database; never use it on real data.</li>
 *   <li>{@link Mode#NONE}: loads nothing.</li>
 * </ul>
 */
@Component
public class SeedData implements ApplicationRunner {

    static final String RESOURCE = "seed-data.json";

    /** Start-up behaviour, set by {@code lodge.seed.mode} ({@code if-empty}, {@code reset} or {@code none}). */
    public enum Mode { IF_EMPTY, RESET, NONE }

    private final CabinRepository cabins;
    private final BookingRepository bookings;
    private final BookingPriceCalculator priceCalculator;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Mode mode;

    public SeedData(CabinRepository cabins, BookingRepository bookings, BookingPriceCalculator priceCalculator,
                    JdbcClient jdbc, PlatformTransactionManager transactionManager,
                    @Value("${lodge.seed.mode:if-empty}") Mode mode) {
        this.cabins = cabins;
        this.bookings = bookings;
        this.priceCalculator = priceCalculator;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.mode = mode;
    }

    @Override
    public void run(ApplicationArguments args) {
        switch (mode) {
            case IF_EMPTY -> transaction.executeWithoutResult(status -> {
                // Serialises start-up seeding between instances sharing one database.
                jdbc.sql("LOCK TABLE cabin IN EXCLUSIVE MODE").update();
                if (cabins.findAll().isEmpty()) {
                    load();
                }
            });
            case RESET -> reset();
            case NONE -> { }
        }
    }

    /** Deletes every cabin, booking, history event and idempotency key, restarts the ids and loads the seed. */
    public void reset() {
        transaction.executeWithoutResult(status -> {
            jdbc.sql("TRUNCATE booking_event, idempotency_key, booking, cabin RESTART IDENTITY").update();
            load();
        });
    }

    /** Stores the seed cabins and bookings. Fails start-up if the file is missing or refers to an unknown cabin. */
    void load() {
        Seed seed = read();
        for (SeedCabin c : seed.cabins()) {
            cabins.save(new Cabin(null, c.name(), c.sleeps(), c.nightlyRate()));
        }
        for (SeedBooking b : seed.bookings()) {
            Cabin cabin = cabins.findById(b.cabinId()).orElseThrow(() ->
                    new IllegalStateException(RESOURCE + " books unknown cabin " + b.cabinId()));
            bookings.save(new Booking(null, b.cabinId(), b.checkIn(), b.checkOut(), b.guests(), b.guestName(),
                    b.phone(), priceCalculator.totalFor(cabin, b.checkIn(), b.checkOut())));
        }
    }

    private static Seed read() {
        try (InputStream in = SeedData.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " not found on the classpath");
            }
            return JsonMapper.builder().build().readValue(in, Seed.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + RESOURCE, e);
        }
    }

    record Seed(List<SeedCabin> cabins, List<SeedBooking> bookings) {}

    record SeedCabin(String name, int sleeps, BigDecimal nightlyRate) {}

    record SeedBooking(long cabinId, LocalDate checkIn, LocalDate checkOut, int guests, String guestName, String phone) {}
}
