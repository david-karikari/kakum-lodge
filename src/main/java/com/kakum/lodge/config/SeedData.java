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
 * Loads the demo data from {@value #RESOURCE}, pricing each booking with the real calculator.
 * {@code lodge.seed.mode}: {@code if-empty} (default) seeds only a database without cabins; {@code none} never seeds.
 */
@Component
public class SeedData implements ApplicationRunner {

    static final String RESOURCE = "seed-data.json";

    public enum Mode { IF_EMPTY, NONE }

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
        if (mode == Mode.IF_EMPTY) {
            transaction.executeWithoutResult(status -> {
                // Instances starting together against one database seed it once.
                jdbc.sql("LOCK TABLE cabin IN EXCLUSIVE MODE").update();
                if (cabins.findAll().isEmpty()) {
                    load();
                }
            });
        }
    }

    public void load() {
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
