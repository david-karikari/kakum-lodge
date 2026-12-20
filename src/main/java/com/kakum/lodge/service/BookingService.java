package com.kakum.lodge.service;

import com.kakum.lodge.dto.BookingRequest;
import com.kakum.lodge.dto.BookingResponse;
import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.Cabin;
import com.kakum.lodge.repository.BookingRepository;
import com.kakum.lodge.repository.CabinRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class BookingService {

    private final BookingRepository bookings;
    private final CabinRepository cabins;
    private final BookingPriceCalculator priceCalculator;

    public BookingService(BookingRepository bookings, CabinRepository cabins,
                          BookingPriceCalculator priceCalculator) {
        this.bookings = bookings;
        this.cabins = cabins;
        this.priceCalculator = priceCalculator;
    }

    public List<BookingResponse> list(Long cabinId) {
        List<Booking> found = cabinId == null ? bookings.findAll() : bookings.findByCabinId(cabinId);
        return found.stream().map(BookingService::toResponse).toList();
    }

    public BookingResponse get(Long id) { return toResponse(find(id)); }

    public BookingResponse create(BookingRequest r) {
        checkRequest(r);
        Cabin cabin = findCabin(r.cabinId());
        checkCapacity(cabin, r.guests());
        ensureNoOverlap(r.cabinId(), r.checkIn(), r.checkOut(), null);
        BigDecimal totalPrice = priceCalculator.totalFor(cabin, r.checkIn(), r.checkOut());
        Booking saved = bookings.save(new Booking(null, r.cabinId(), r.checkIn(), r.checkOut(),
                r.guests(), r.guestName(), r.phone(), totalPrice));
        return toResponse(saved);
    }

    public BookingResponse update(Long id, BookingRequest r) {
        Booking current = find(id);
        checkRequest(r);
        Cabin cabin = findCabin(r.cabinId());
        checkCapacity(cabin, r.guests());
        ensureNoOverlap(r.cabinId(), r.checkIn(), r.checkOut(), id);
        Booking saved = bookings.save(new Booking(id, r.cabinId(), r.checkIn(), r.checkOut(),
                r.guests(), r.guestName(), r.phone(), priceForUpdate(current, cabin, r)));
        return toResponse(saved);
    }

    public void delete(Long id) {
        find(id);
        bookings.deleteById(id);
    }

    /** Checks that need no lock and keep the original error precedence: unknown cabin (404), then dates (400). */
    private void checkRequest(BookingRequest r) {
        if (!cabins.existsById(r.cabinId())) {
            throw new NotFoundException("Cabin " + r.cabinId() + " not found");
        }
        if (!r.checkOut().isAfter(r.checkIn())) {
            throw new BadRequestException("Check-out must be after check-in");
        }
    }

    private void checkCapacity(Cabin cabin, int guests) {
        if (guests > cabin.getSleeps()) {
            throw new BadRequestException("Too many guests for cabin " + cabin.getId(),
                    Map.of("guests", "must not exceed the cabin's capacity of " + cabin.getSleeps()));
        }
    }

    /**
     * Rejects the stay if it shares a night with another active booking of the same cabin.
     * {@code excludedBookingId} lets an update ignore the booking being updated.
     * The message names dates only, never the other guest's details.
     */
    private void ensureNoOverlap(Long cabinId, LocalDate checkIn, LocalDate checkOut, Long excludedBookingId) {
        bookings.findByCabinId(cabinId).stream()
                .filter(existing -> !Objects.equals(existing.getId(), excludedBookingId))
                .filter(existing -> existing.overlaps(checkIn, checkOut))
                .findFirst()
                .ifPresent(existing -> {
                    throw new ConflictException("Cabin " + cabinId + " is already booked from "
                            + existing.getCheckIn() + " to " + existing.getCheckOut());
                });
    }

    /** Keeps the agreed price unless the stay itself (cabin or dates) changes; then prices at today's rate. */
    private BigDecimal priceForUpdate(Booking current, Cabin targetCabin, BookingRequest r) {
        return current.isSameStay(r.cabinId(), r.checkIn(), r.checkOut())
                ? current.getTotalPrice()
                : priceCalculator.totalFor(targetCabin, r.checkIn(), r.checkOut());
    }

    private Booking find(Long id) {
        return bookings.findById(id).orElseThrow(() -> new NotFoundException("Booking " + id + " not found"));
    }

    private Cabin findCabin(Long cabinId) {
        return cabins.findById(cabinId).orElseThrow(() -> new NotFoundException("Cabin " + cabinId + " not found"));
    }

    static BookingResponse toResponse(Booking b) {
        return new BookingResponse(b.getId(), b.getCabinId(), b.getCheckIn(), b.getCheckOut(),
                b.getGuests(), b.getGuestName(), b.getPhone(),
                BookingPriceCalculator.nights(b.getCheckIn(), b.getCheckOut()), b.getTotalPrice());
    }
}
