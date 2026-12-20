package com.kakum.lodge.repository;

import com.kakum.lodge.model.Cabin;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * Holds the cabins, sorted by id. Reads take no lock. Saves are serialised, so assigning a new id and
 * storing the cabin happen as one step: a reader never sees cabin {@code n + 1} before cabin {@code n}
 * exists, and ids are handed out in the order cabins are stored. Seed data is loaded by
 * {@code config.SeedData}, not here.
 */
@Repository
public class CabinRepository {

    private final ConcurrentSkipListMap<Long, Cabin> store = new ConcurrentSkipListMap<>();
    private long lastId;

    public List<Cabin> findAll() {
        return List.copyOf(store.values());
    }

    public Optional<Cabin> findById(Long id) { return Optional.ofNullable(store.get(id)); }

    public boolean existsById(Long id) { return store.containsKey(id); }

    public synchronized Cabin save(Cabin cabin) {
        Long id = cabin.getId() != null ? cabin.getId() : ++lastId;
        lastId = Math.max(lastId, id);
        Cabin saved = new Cabin(id, cabin.getName(), cabin.getSleeps(), cabin.getNightlyRate());
        store.put(id, saved);
        return saved;
    }

    public synchronized void deleteById(Long id) { store.remove(id); }
}
