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

/**
 * Append-only booking history, kept separately from the active bookings so that cancelled bookings
 * keep their history while disappearing from the normal booking endpoints.
 * <p>
 * Appends are serialised by one lock: the event id is assigned and the event stored as a single step,
 * so event ids follow the order in which events were appended, across all bookings. Appends are rare
 * and cheap, so one lock costs nothing noticeable. Reads take no lock: each booking's history is an
 * immutable list replaced as a whole, so readers never see a half-written list and always get events
 * oldest first. There is deliberately no update or delete operation.
 */
@Repository
public class BookingHistoryRepository {

    private final Map<Long, List<BookingEvent>> eventsByBooking = new ConcurrentHashMap<>();
    private final Object appendLock = new Object();
    private long lastEventId;

    public BookingEvent append(Long bookingId, BookingEventType type, Instant occurredAt,
                               Booking before, Booking after) {
        synchronized (appendLock) {
            BookingEvent event = new BookingEvent(++lastEventId, bookingId, type, occurredAt, before, after);
            List<BookingEvent> updated = new ArrayList<>(findByBookingId(bookingId));
            updated.add(event);
            eventsByBooking.put(bookingId, List.copyOf(updated));
            return event;
        }
    }

    /** The booking's events, oldest first, as an immutable list; empty if it has none. */
    public List<BookingEvent> findByBookingId(Long bookingId) {
        return eventsByBooking.getOrDefault(bookingId, List.of());
    }
}
