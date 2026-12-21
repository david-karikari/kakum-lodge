package com.kakum.lodge.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/** An active booking. Immutable, so an instance can double as a history snapshot. */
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
    /** Agreed when the stay was booked or last re-dated; never recomputed from the cabin's current rate. */
    public BigDecimal getTotalPrice() { return totalPrice; }

    public Booking withId(Long newId) {
        return new Booking(newId, cabinId, checkIn, checkOut, guests, guestName, phone, totalPrice);
    }

    /** Stays are half-open {@code [checkIn, checkOut)}, so back-to-back stays do not overlap. */
    public boolean overlaps(LocalDate otherCheckIn, LocalDate otherCheckOut) {
        return checkIn.isBefore(otherCheckOut) && otherCheckIn.isBefore(checkOut);
    }

    /** Value equality; prices compare by amount, so 2700.0 equals 2700.00. */
    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Booking b)) {
            return false;
        }
        return guests == b.guests && Objects.equals(id, b.id) && Objects.equals(cabinId, b.cabinId)
                && Objects.equals(checkIn, b.checkIn) && Objects.equals(checkOut, b.checkOut)
                && Objects.equals(guestName, b.guestName) && Objects.equals(phone, b.phone)
                && (totalPrice == null ? b.totalPrice == null : b.totalPrice != null && totalPrice.compareTo(b.totalPrice) == 0);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, cabinId, checkIn, checkOut, guests, guestName, phone,
                totalPrice == null ? null : totalPrice.stripTrailingZeros());
    }

    /** Same cabin and dates; anything else must be re-priced. */
    public boolean isSameStay(Long otherCabinId, LocalDate otherCheckIn, LocalDate otherCheckOut) {
        return cabinId.equals(otherCabinId) && checkIn.equals(otherCheckIn) && checkOut.equals(otherCheckOut);
    }
}
