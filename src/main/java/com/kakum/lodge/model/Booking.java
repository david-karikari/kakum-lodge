package com.kakum.lodge.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * An active booking. Immutable: a change produces a new instance, so an instance can be kept
 * as a history snapshot safely.
 */
public class Booking {
    private final Long id;
    private final Long cabinId;
    private final LocalDate checkIn;
    private final LocalDate checkOut;
    private final int guests;
    private final String guestName;
    private final String phone;
    private final BigDecimal totalPrice;

    public Booking(Long id, Long cabinId, LocalDate checkIn, LocalDate checkOut,
                   int guests, String guestName, String phone, BigDecimal totalPrice) {
        this.id = id;
        this.cabinId = cabinId;
        this.checkIn = checkIn;
        this.checkOut = checkOut;
        this.guests = guests;
        this.guestName = guestName;
        this.phone = phone;
        this.totalPrice = totalPrice;
    }

    public Long getId() { return id; }
    public Long getCabinId() { return cabinId; }
    public LocalDate getCheckIn() { return checkIn; }
    public LocalDate getCheckOut() { return checkOut; }
    public int getGuests() { return guests; }
    public String getGuestName() { return guestName; }
    public String getPhone() { return phone; }
    /** The price agreed when the stay was booked (or last re-dated); never recomputed from the cabin later. */
    public BigDecimal getTotalPrice() { return totalPrice; }

    /** A copy of this booking with the given id; used by the repository when assigning ids. */
    public Booking withId(Long newId) {
        return new Booking(newId, cabinId, checkIn, checkOut, guests, guestName, phone, totalPrice);
    }

    /**
     * Whether this stay shares at least one night with the stay {@code [otherCheckIn, otherCheckOut)}.
     * Stays are half-open: the check-out day is free, so back-to-back stays do not overlap.
     */
    public boolean overlaps(LocalDate otherCheckIn, LocalDate otherCheckOut) {
        return checkIn.isBefore(otherCheckOut) && otherCheckIn.isBefore(checkOut);
    }

    /** Whether a new request changes the stay itself (cabin or dates), which requires re-pricing. */
    public boolean isSameStay(Long otherCabinId, LocalDate otherCheckIn, LocalDate otherCheckOut) {
        return cabinId.equals(otherCabinId) && checkIn.equals(otherCheckIn) && checkOut.equals(otherCheckOut);
    }
}
