package com.kakum.lodge.repository;

import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.model.BookingEventType;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Append-only booking history, kept separately from the active bookings so that cancelled bookings
 * keep their history while disappearing from the normal booking endpoints.
 * <p>
 * Each booking's history is an immutable list that is replaced atomically on append ({@code compute}),
 * so readers never see a half-written list and always get events oldest first.
 * There is deliberately no update or delete operation.
 */
@Repository
public class BookingHistoryRepository {

    private final Map<Long, List<BookingEvent>> eventsByBooking = new ConcurrentHashMap<>();
    private final AtomicLong eventIds = new AtomicLong();

    public BookingEvent append(Long bookingId, BookingEventType type, Instant occurredAt,
                               Booking before, Booking after) {
        BookingEvent[] appended = new BookingEvent[1];
        eventsByBooking.compute(bookingId, (id, existing) -> {
            appended[0] = new BookingEvent(eventIds.incrementAndGet(), id, type, occurredAt, before, after);
            List<BookingEvent> updated = existing == null ? new ArrayList<>() : new ArrayList<>(existing);
            updated.add(appended[0]);
            return List.copyOf(updated);
        });
        return appended[0];
    }

    /** The booking's events, oldest first, as an immutable list; empty if it has none. */
    public List<BookingEvent> findByBookingId(Long bookingId) {
        return eventsByBooking.getOrDefault(bookingId, List.of());
    }
}
