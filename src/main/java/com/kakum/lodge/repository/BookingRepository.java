package com.kakum.lodge.repository;

import com.kakum.lodge.model.Booking;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * Holds active bookings only; cancelled bookings live on in the booking history.
 * <p>
 * Bookings are kept sorted by id, and also indexed by cabin, so {@link #findByCabinId} reads only that
 * cabin's bookings instead of scanning and sorting all of them. Reads take no lock. Writes are
 * serialised, so id assignment, the store and the cabin index change together. Seed data is loaded by
 * {@code config.SeedData}, not here.
 */
@Repository
public class BookingRepository {

    private final ConcurrentSkipListMap<Long, Booking> store = new ConcurrentSkipListMap<>();
    private final Map<Long, ConcurrentSkipListMap<Long, Booking>> byCabin = new ConcurrentHashMap<>();
    private long lastId;

    public List<Booking> findAll() {
        return List.copyOf(store.values());
    }

    public List<Booking> findByCabinId(Long cabinId) {
        Map<Long, Booking> bookings = byCabin.get(cabinId);
        return bookings == null ? List.of() : List.copyOf(bookings.values());
    }

    public Optional<Booking> findById(Long id) { return Optional.ofNullable(store.get(id)); }

    public synchronized Booking save(Booking booking) {
        Booking saved = booking.getId() != null ? booking : booking.withId(++lastId);
        lastId = Math.max(lastId, saved.getId());
        Booking previous = store.put(saved.getId(), saved);
        byCabin.computeIfAbsent(saved.getCabinId(), id -> new ConcurrentSkipListMap<>()).put(saved.getId(), saved);
        if (previous != null && !Objects.equals(previous.getCabinId(), saved.getCabinId())) {
            removeFromCabinIndex(previous);
        }
        return saved;
    }

    public synchronized void deleteById(Long id) {
        Booking removed = store.remove(id);
        if (removed != null) {
            removeFromCabinIndex(removed);
        }
    }

    private void removeFromCabinIndex(Booking booking) {
        Map<Long, Booking> bookings = byCabin.get(booking.getCabinId());
        if (bookings != null) {
            bookings.remove(booking.getId());
        }
    }
}
