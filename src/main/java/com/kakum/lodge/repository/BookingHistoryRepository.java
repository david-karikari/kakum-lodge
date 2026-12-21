package com.kakum.lodge.repository;

import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.model.BookingEventType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Append-only history in {@code booking_event}, separate from the active bookings so a cancelled booking keeps
 * its history. Snapshots are stored as JSON. Events are appended in the transaction of the change they record,
 * while the booking (or, at creation, its cabin) is locked, so a booking's event ids follow the order of its changes.
 */
@Repository
public class BookingHistoryRepository {

    /** Independent of the web layer's JSON settings, so the stored format cannot change by accident. */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;

    public BookingHistoryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public BookingEvent append(Long bookingId, BookingEventType type, Instant occurredAt,
                               Booking before, Booking after) {
        Long eventId = jdbc.sql("""
                        INSERT INTO booking_event (booking_id, type, occurred_at, before_snapshot, after_snapshot)
                        VALUES (?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb)) RETURNING event_id""")
                .params(bookingId, type.name(), OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC),
                        toJson(before), toJson(after))
                .query(Long.class).single();
        return new BookingEvent(eventId, bookingId, type, occurredAt, before, after);
    }

    public List<BookingEvent> findByBookingId(Long bookingId) {
        return List.copyOf(jdbc.sql("""
                        SELECT event_id, booking_id, type, occurred_at, before_snapshot, after_snapshot
                        FROM booking_event WHERE booking_id = ? ORDER BY event_id""")
                .param(bookingId)
                .query((rs, row) -> toEvent(rs))
                .list());
    }

    private BookingEvent toEvent(ResultSet rs) throws SQLException {
        return new BookingEvent(rs.getLong("event_id"), rs.getLong("booking_id"),
                BookingEventType.valueOf(rs.getString("type")),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                fromJson(rs.getString("before_snapshot")), fromJson(rs.getString("after_snapshot")));
    }

    private String toJson(Booking booking) {
        return booking == null ? null : JSON.writeValueAsString(Snapshot.of(booking));
    }

    private Booking fromJson(String value) {
        return value == null ? null : JSON.readValue(value, Snapshot.class).toBooking();
    }

    /** Stored as JSON: renaming a field needs a data migration. */
    record Snapshot(Long id, Long cabinId, LocalDate checkIn, LocalDate checkOut, int guests,
                            String guestName, String phone, BigDecimal totalPrice) {

        static Snapshot of(Booking b) {
            return new Snapshot(b.getId(), b.getCabinId(), b.getCheckIn(), b.getCheckOut(), b.getGuests(),
                    b.getGuestName(), b.getPhone(), b.getTotalPrice());
        }

        Booking toBooking() {
            return new Booking(id, cabinId, checkIn, checkOut, guests, guestName, phone, totalPrice);
        }
    }
}
