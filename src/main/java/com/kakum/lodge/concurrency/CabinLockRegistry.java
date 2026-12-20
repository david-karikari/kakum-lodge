package com.kakum.lodge.concurrency;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * One lock per cabin, so that "check the cabin's calendar, then write" happens as a single step
 * for that cabin while other cabins proceed in parallel.
 * <p>
 * Deadlock avoidance: when several cabins are needed (moving a booking between cabins) the locks are
 * always taken in ascending cabin id and released in reverse order, so two threads can never wait on
 * each other in a cycle.
 * <p>
 * Callers must only ask for locks of cabins that exist (or existed), so the map stays bounded by the
 * number of cabins. Lock objects are never removed: removing one while another thread is about to use
 * it would let two threads hold "the" lock for the same cabin.
 * <p>
 * Limitation: these are JVM-local locks. They do not coordinate several application instances.
 */
@Component
public class CabinLockRegistry {

    private final ConcurrentHashMap<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

    public <T> T withCabinLocks(Collection<Long> cabinIds, Supplier<T> action) {
        List<Long> ordered = cabinIds.stream().distinct().sorted().toList();
        List<ReentrantLock> acquired = new ArrayList<>(ordered.size());
        try {
            for (Long cabinId : ordered) {
                ReentrantLock lock = locks.computeIfAbsent(cabinId, id -> new ReentrantLock());
                lock.lock();
                acquired.add(lock);
            }
            return action.get();
        } finally {
            for (int i = acquired.size() - 1; i >= 0; i--) {
                acquired.get(i).unlock();
            }
        }
    }

    public <T> T withCabinLock(Long cabinId, Supplier<T> action) {
        return withCabinLocks(List.of(cabinId), action);
    }

    /** Visible for tests: whether any thread currently holds the given cabin's lock. */
    boolean isLocked(Long cabinId) {
        ReentrantLock lock = locks.get(cabinId);
        return lock != null && lock.isLocked();
    }

    /** Visible for tests: number of cabins that have a lock object. */
    int lockCount() {
        return locks.size();
    }
}
