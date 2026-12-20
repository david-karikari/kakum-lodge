package com.kakum.lodge.support;

/** Builds booking request bodies for API tests. */
public final class BookingJson {

    private BookingJson() {}

    public static String booking(long cabinId, String checkIn, String checkOut, int guests) {
        return booking(cabinId, checkIn, checkOut, guests, "Abena Boateng", "0244000111");
    }

    public static String booking(long cabinId, String checkIn, String checkOut, int guests, String name, String phone) {
        return """
                {"cabinId":%d,"checkIn":"%s","checkOut":"%s","guests":%d,"guestName":"%s","phone":"%s"}
                """.formatted(cabinId, checkIn, checkOut, guests, name, phone);
    }
}
