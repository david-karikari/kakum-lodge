package com.kakum.lodge.config;

import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import com.kakum.lodge.service.BookingPriceCalculator;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Loads the demo cabins and bookings from {@value #RESOURCE} on the classpath at start-up, so seed values
 * live in a data file rather than in the repositories. Cabins are stored first (ids 1, 2, 3, …), then the
 * bookings, each priced with the real {@link BookingPriceCalculator} so seed prices follow the same rule as
 * any other booking. The data is in memory only, so it is loaded again on every start.
 */
@Component
public class SeedData implements ApplicationRunner {

    static final String RESOURCE = "seed-data.json";

    private final CabinRepository cabins;
    private final BookingRepository bookings;
    private final BookingPriceCalculator priceCalculator;

    public SeedData(CabinRepository cabins, BookingRepository bookings, BookingPriceCalculator priceCalculator) {
        this.cabins = cabins;
        this.bookings = bookings;
        this.priceCalculator = priceCalculator;
    }

    @Override
    public void run(ApplicationArguments args) {
        load();
    }

    /** Stores the seed cabins and bookings. Fails start-up if the file is missing or refers to an unknown cabin. */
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
