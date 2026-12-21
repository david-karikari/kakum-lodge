package com.kakum.lodge.support;

import com.kakum.lodge.config.SeedData;
import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.repository.BookingHistoryRepository;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import com.kakum.lodge.service.AvailabilityService;
import com.kakum.lodge.service.BookingLocks;
import com.kakum.lodge.service.BookingService;
import com.kakum.lodge.service.CabinService;
import com.kakum.lodge.service.IdempotencyRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;

/**
 * The real, database-backed services and repositories of a {@link DatabaseTest}, in one place. Seed state
 * after {@link #reset()}: cabins 1 Canopy (sleeps 2, 650.00), 2 Riverside (4, 900.00), 3 Forest Family
 * (6, 1200.00); booking 1 in cabin 2 from 2026-12-20 to 2026-12-23 for 3 guests, booking 2 in cabin 1 from
 * 2026-12-27 to 2026-12-29 for 2 guests; no history and no idempotency keys; the clock at {@link #START}.
 */
public class ServiceFixture {

    public static final Instant START = Instant.parse("2026-12-20T08:00:00Z");

    private static final String LOCK_NOT_AVAILABLE = "55P03";

    public final MutableClock clock;
    public final CabinRepository cabins;
    public final BookingRepository bookings;
    public final BookingHistoryRepository history;
    public final BookingLocks locks;
    public final IdempotencyRegistry idempotency;
    public final BookingService bookingService;
    public final CabinService cabinService;
    public final AvailabilityService availabilityService;
    public final JdbcClient jdbc;
    /** Runs code in a transaction of its own, on its own connection, even when called inside another one. */
    public final TransactionTemplate newTransaction;
    private final PlatformTransactionManager transactionManager;
    private final SeedData seedData;

    public ServiceFixture(MutableClock clock, CabinRepository cabins, BookingRepository bookings,
                          BookingHistoryRepository history, BookingLocks locks, IdempotencyRegistry idempotency,
                          BookingService bookingService, CabinService cabinService,
                          AvailabilityService availabilityService, JdbcClient jdbc,
                          PlatformTransactionManager transactionManager, SeedData seedData) {
        this.clock = clock;
        this.cabins = cabins;
        this.bookings = bookings;
        this.history = history;
        this.locks = locks;
        this.idempotency = idempotency;
        this.bookingService = bookingService;
        this.cabinService = cabinService;
        this.availabilityService = availabilityService;
        this.jdbc = jdbc;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transactionManager = transactionManager;
        this.seedData = seedData;
    }

    /** For tests that repeat a race many times in one method. */
    public void reset() {
        clock.set(START);
        ResetDatabaseListener.resetDatabase(jdbc, transactionManager, seedData);
    }

    /**
     * Whether another transaction holds a row lock on {@code table}'s row {@code id}, found by trying to lock it
     * without waiting from a separate transaction. {@code table} must be a fixed table name, never input.
     */
    public boolean isRowLockedElsewhere(String table, long id) {
        try {
            newTransaction.executeWithoutResult(status ->
                    jdbc.sql("SELECT id FROM " + table + " WHERE id = ? FOR UPDATE NOWAIT").param(id).query(Long.class).optional());
            return false;
        } catch (DataAccessException e) {
            if (e.getMostSpecificCause() instanceof SQLException sql && LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                return true;
            }
            throw e;
        }
    }

    /** Number of database sessions of this database currently waiting for a lock. */
    public int sessionsWaitingForALock() {
        return jdbc.sql("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'""")
                .query(Integer.class).single();
    }

    public static BookingRequest request(long cabinId, String checkIn, String checkOut, int guests) {
        return new BookingRequest(cabinId, LocalDate.parse(checkIn), LocalDate.parse(checkOut), guests,
                "Test Guest", "0200000000");
    }
}
