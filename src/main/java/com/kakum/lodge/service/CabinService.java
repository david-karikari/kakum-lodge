package com.kakum.lodge.service;

import com.kakum.lodge.concurrency.CabinLockRegistry;
import com.kakum.lodge.dto.CabinRequest;
import com.kakum.lodge.dto.CabinResponse;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.mapper.CabinMapper;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class CabinService {

    private final CabinRepository cabins;
    private final BookingRepository bookings;
    private final CabinLockRegistry cabinLocks;

    public CabinService(CabinRepository cabins, BookingRepository bookings, CabinLockRegistry cabinLocks) {
        this.cabins = cabins;
        this.bookings = bookings;
        this.cabinLocks = cabinLocks;
    }

    public List<CabinResponse> list() { return cabins.findAll().stream().map(CabinMapper::toResponse).toList(); }

    public CabinResponse get(Long id) { return CabinMapper.toResponse(find(id)); }

    public CabinResponse create(CabinRequest request) {
        return CabinMapper.toResponse(cabins.save(new Cabin(null, request.name(), request.sleeps(), request.nightlyRate())));
    }

    /**
     * Runs under the cabin's lock, the same lock booking writes use, so a booking is always priced
     * and capacity-checked against one consistent version of the cabin.
     * Capacity cannot drop below the largest party already booked into the cabin (409);
     * those bookings would otherwise break the capacity rule and could no longer be edited.
     */
    public CabinResponse update(Long id, CabinRequest request) {
        find(id);
        return cabinLocks.withCabinLock(id, () -> {
            find(id);
            int largestParty = bookings.findByCabinId(id).stream().mapToInt(Booking::getGuests).max().orElse(0);
            if (request.sleeps() < largestParty) {
                throw new ConflictException("Cabin " + id + " has a booking for " + largestParty
                        + " guests; sleeps cannot be lower than " + largestParty);
            }
            return CabinMapper.toResponse(cabins.save(new Cabin(id, request.name(), request.sleeps(), request.nightlyRate())));
        });
    }

    /** A cabin with active bookings cannot be deleted (409); its bookings would otherwise be orphaned. */
    public void delete(Long id) {
        find(id);
        cabinLocks.withCabinLock(id, () -> {
            find(id);
            if (!bookings.findByCabinId(id).isEmpty()) {
                throw new ConflictException("Cabin " + id + " has active bookings and cannot be deleted");
            }
            cabins.deleteById(id);
            return Boolean.TRUE;
        });
    }

    private Cabin find(Long id) {
        return cabins.findById(id).orElseThrow(() -> new NotFoundException("Cabin " + id + " not found"));
    }
}
