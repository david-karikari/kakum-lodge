package com.kakum.lodge.repository;

import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.model.Booking;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Active bookings. The exclusion constraint {@code booking_no_overlap} backs up the service's overlap check;
 * a write that still breaks it becomes a {@link ConflictException}.
 */
@Repository
public class BookingRepository {

    private static final String EXCLUSION_VIOLATION = "23P01";

    private static final String COLUMNS = "id, cabin_id, check_in, check_out, guests, guest_name, phone, total_price";

    private static final RowMapper<Booking> BOOKING = (rs, row) -> new Booking(
            rs.getLong("id"), rs.getLong("cabin_id"),
            rs.getObject("check_in", LocalDate.class), rs.getObject("check_out", LocalDate.class),
            rs.getInt("guests"), rs.getString("guest_name"), rs.getString("phone"), rs.getBigDecimal("total_price"));

    private final JdbcClient jdbc;

    public BookingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Booking> findAll() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM booking ORDER BY id").query(BOOKING).list();
    }

    public List<Booking> findByCabinId(Long cabinId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM booking WHERE cabin_id = ? ORDER BY id")
                .param(cabinId).query(BOOKING).list();
    }

    public Optional<Booking> findById(Long id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM booking WHERE id = ?").param(id).query(BOOKING).optional();
    }

    /** Locks the booking's row until the transaction ends, so nobody else can move or cancel it meanwhile. */
    public Optional<Booking> lockById(Long id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM booking WHERE id = ? FOR UPDATE").param(id).query(BOOKING).optional();
    }

    /** Inserts a booking without an id, updates one with an id; an overlapping stay is a {@link ConflictException}. */
    public Booking save(Booking booking) {
        try {
            if (booking.getId() == null) {
                Long id = jdbc.sql("""
                                INSERT INTO booking (cabin_id, check_in, check_out, guests, guest_name, phone, total_price)
                                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                        .params(booking.getCabinId(), booking.getCheckIn(), booking.getCheckOut(), booking.getGuests(),
                                booking.getGuestName(), booking.getPhone(), booking.getTotalPrice())
                        .query(Long.class).single();
                return booking.withId(id);
            }
            jdbc.sql("""
                            UPDATE booking SET cabin_id = ?, check_in = ?, check_out = ?, guests = ?, guest_name = ?,
                                               phone = ?, total_price = ?
                            WHERE id = ?""")
                    .params(booking.getCabinId(), booking.getCheckIn(), booking.getCheckOut(), booking.getGuests(),
                            booking.getGuestName(), booking.getPhone(), booking.getTotalPrice(), booking.getId())
                    .update();
            return booking;
        } catch (DataIntegrityViolationException e) {
            if (isExclusionViolation(e)) {
                throw new ConflictException("Cabin " + booking.getCabinId() + " is already booked for some of the nights from "
                        + booking.getCheckIn() + " to " + booking.getCheckOut());
            }
            throw e;
        }
    }

    public void deleteById(Long id) {
        jdbc.sql("DELETE FROM booking WHERE id = ?").param(id).update();
    }

    private static boolean isExclusionViolation(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && EXCLUSION_VIOLATION.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
