package com.kakum.lodge.repository;

import com.kakum.lodge.model.Cabin;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Cabins in PostgreSQL (table {@code cabin}). Ids come from an identity column. Seed data is loaded by
 * {@code config.SeedData}, not here.
 */
@Repository
public class CabinRepository {

    private static final RowMapper<Cabin> CABIN = (rs, row) -> new Cabin(
            rs.getLong("id"), rs.getString("name"), rs.getInt("sleeps"), rs.getBigDecimal("nightly_rate"));

    private final JdbcClient jdbc;

    public CabinRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Cabin> findAll() {
        return jdbc.sql("SELECT id, name, sleeps, nightly_rate FROM cabin ORDER BY id").query(CABIN).list();
    }

    public Optional<Cabin> findById(Long id) {
        return jdbc.sql("SELECT id, name, sleeps, nightly_rate FROM cabin WHERE id = ?").param(id).query(CABIN).optional();
    }

    public boolean existsById(Long id) {
        return findById(id).isPresent();
    }

    /**
     * Reads the cabin and locks its row ({@code SELECT … FOR UPDATE}) until the current transaction ends. Every
     * booking write and every cabin update or delete takes this lock first, so the checks they make against the
     * cabin and its bookings cannot interleave with another write to the same cabin, in this or any other
     * application instance. Must be called inside a transaction.
     */
    public Optional<Cabin> lockById(Long id) {
        return jdbc.sql("SELECT id, name, sleeps, nightly_rate FROM cabin WHERE id = ? FOR UPDATE")
                .param(id).query(CABIN).optional();
    }

    /** Inserts a cabin without an id (the database assigns one) or updates the cabin with the given id. */
    public Cabin save(Cabin cabin) {
        if (cabin.getId() == null) {
            Long id = jdbc.sql("INSERT INTO cabin (name, sleeps, nightly_rate) VALUES (?, ?, ?) RETURNING id")
                    .params(cabin.getName(), cabin.getSleeps(), cabin.getNightlyRate())
                    .query(Long.class).single();
            return new Cabin(id, cabin.getName(), cabin.getSleeps(), cabin.getNightlyRate());
        }
        jdbc.sql("UPDATE cabin SET name = ?, sleeps = ?, nightly_rate = ? WHERE id = ?")
                .params(cabin.getName(), cabin.getSleeps(), cabin.getNightlyRate(), cabin.getId())
                .update();
        return cabin;
    }

    public void deleteById(Long id) {
        jdbc.sql("DELETE FROM cabin WHERE id = ?").param(id).update();
    }
}
