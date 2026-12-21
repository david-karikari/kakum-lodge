package com.kakum.lodge.service;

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
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class CabinService {

    private final CabinRepository cabins;
    private final BookingRepository bookings;

    public CabinService(CabinRepository cabins, BookingRepository bookings) {
        this.cabins = cabins;
        this.bookings = bookings;
    }

    public List<CabinResponse> list() { return cabins.findAll().stream().map(CabinMapper::toResponse).toList(); }

    public CabinResponse get(Long id) { return CabinMapper.toResponse(find(id)); }

    @Transactional
    public CabinResponse create(CabinRequest request) {
        return CabinMapper.toResponse(cabins.save(new Cabin(null, request.name(), request.sleeps(), request.nightlyRate())));
    }

    /**
     * Holds the cabin's row lock, like booking writes, so no booking is priced or capacity-checked against a cabin
     * that is half-way through changing. {@code sleeps} cannot drop below the largest booked party.
     */
    @Transactional
    public CabinResponse update(Long id, CabinRequest request) {
        lock(id);
        int largestParty = bookings.findByCabinId(id).stream().mapToInt(Booking::getGuests).max().orElse(0);
        if (request.sleeps() < largestParty) {
            throw new ConflictException("Cabin " + id + " has a booking for " + largestParty
                    + " guests; sleeps cannot be lower than " + largestParty);
        }
        return CabinMapper.toResponse(cabins.save(new Cabin(id, request.name(), request.sleeps(), request.nightlyRate())));
    }

    @Transactional
    public void delete(Long id) {
        lock(id);
        if (!bookings.findByCabinId(id).isEmpty()) {
            throw new ConflictException("Cabin " + id + " has active bookings and cannot be deleted");
        }
        cabins.deleteById(id);
    }

    private Cabin lock(Long id) {
        return cabins.lockById(id).orElseThrow(() -> new NotFoundException("Cabin " + id + " not found"));
    }

    private Cabin find(Long id) {
        return cabins.findById(id).orElseThrow(() -> new NotFoundException("Cabin " + id + " not found"));
    }
}
