package com.kakum.lodge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static com.kakum.lodge.support.BookingJson.booking;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Overlap, capacity and cabin-deletion rules over HTTP. Seed booking 1: cabin 2, 2026-12-20..23. */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class BookingRulesApiTest {

    @Autowired
    private MockMvc mockMvc;

    private static MockHttpServletRequestBuilder postBooking(String body) {
        return post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder putBooking(long id, String body) {
        return put("/api/v1/bookings/" + id).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void overlappingBookingIsRejectedWith409InTheApiErrorShapeWithoutTheOtherGuestsDetails() throws Exception {
        mockMvc.perform(postBooking(booking(2, "2026-12-21", "2026-12-22", 2)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value("Cabin 2 is already booked from 2026-12-20 to 2026-12-23"))
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.fields").isEmpty())
                .andExpect(content().string(not(containsString("Efua"))))
                .andExpect(content().string(not(containsString("0246677889"))));

        mockMvc.perform(get("/api/v1/bookings").param("cabinId", "2"))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void backToBackBookingsAreAccepted() throws Exception {
        mockMvc.perform(postBooking(booking(2, "2026-12-17", "2026-12-20", 2))).andExpect(status().isCreated());
        mockMvc.perform(postBooking(booking(2, "2026-12-23", "2026-12-26", 2))).andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/bookings").param("cabinId", "2")).andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void updateOntoAnotherBookingIs409AndTheBookingIsUnchanged() throws Exception {
        mockMvc.perform(putBooking(2, booking(2, "2026-12-22", "2026-12-24", 2)))
                .andExpect(status().isConflict());

        mockMvc.perform(get("/api/v1/bookings/2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cabinId").value(1))
                .andExpect(jsonPath("$.checkIn").value("2026-12-27"))
                .andExpect(jsonPath("$.guestName").value("Kwame Owusu"));
    }

    @Test
    void updateWithinItsOwnDatesDoesNotConflictWithItself() throws Exception {
        mockMvc.perform(putBooking(1, booking(2, "2026-12-21", "2026-12-23", 3, "Efua Sarpong", "0246677889")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checkIn").value("2026-12-21"));
    }

    @Test
    void aDateOutsideTheYears1To9999Is400ForBookingsAndAvailability() throws Exception {
        String[][] stays = {{"+6000000-01-01", "+6000000-01-02", "checkIn"}, {"9999-12-31", "+10000-01-01", "checkOut"},
                {"0000-12-31", "0001-01-01", "checkIn"}};
        for (String[] stay : stays) {
            mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON)
                            .content(booking(3, stay[0], stay[1], 2, "Ama Mensah", "0241234567")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fields." + stay[2]).value("must be between the years 1 and 9999"));
            mockMvc.perform(get("/api/v1/cabins/available").param("checkIn", stay[0]).param("checkOut", stay[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fields." + stay[2]).exists());
        }
        for (String[] stay : new String[][]{{"9999-12-30", "9999-12-31"}, {"0001-01-01", "0001-01-02"}}) {
            mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON)
                            .content(booking(3, stay[0], stay[1], 2, "Ama Mensah", "0241234567")))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.checkIn").value(stay[0]));
        }
    }

    @Test
    void aStayLongerThan365NightsIs400AndIsNotStored() throws Exception {
        mockMvc.perform(postBooking(booking(3, "2027-01-01", "2207-01-01", 2)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Stay is too long"))
                .andExpect(jsonPath("$.fields.checkOut").value("must be at most 365 nights after check-in"));
        mockMvc.perform(postBooking(booking(3, "2027-01-01", "+100000-01-01", 2)))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/bookings")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mockMvc.perform(postBooking(booking(3, "2027-01-01", "2028-01-01", 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.nights").value(365));
    }

    @Test
    void cancellingABookingFreesItsNights() throws Exception {
        mockMvc.perform(delete("/api/v1/bookings/1")).andExpect(status().isNoContent());
        mockMvc.perform(postBooking(booking(2, "2026-12-20", "2026-12-23", 2))).andExpect(status().isCreated());
    }

    @Test
    void tooManyGuestsIs400WithAFieldError() throws Exception {
        mockMvc.perform(postBooking(booking(1, "2027-03-01", "2027-03-02", 20)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.guests").value("must not exceed the cabin's capacity of 2"));
    }

    @Test
    void existingErrorPrecedenceIsKept() throws Exception {
        // Unknown cabin is still 404 even though the dates are also invalid and guests exceed any cabin.
        mockMvc.perform(postBooking(booking(99, "2027-01-08", "2027-01-08", 50))).andExpect(status().isNotFound());
        // Invalid dates are still 400 before overlap is considered.
        mockMvc.perform(postBooking(booking(2, "2026-12-22", "2026-12-21", 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Check-out must be after check-in"))
                .andExpect(jsonPath("$.fields.checkOut").value("must be after check-in"));
        // Unknown booking on update is still 404.
        mockMvc.perform(putBooking(999, booking(3, "2027-01-08", "2027-01-11", 2))).andExpect(status().isNotFound());
    }

    @Test
    void aCabinsCapacityCannotDropBelowAnExistingBookingSoThatBookingStaysEditable() throws Exception {
        mockMvc.perform(put("/api/v1/cabins/2").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Riverside\",\"sleeps\":2,\"nightlyRate\":900.00}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Cabin 2 has a booking for 3 guests; sleeps cannot be lower than 3"))
                .andExpect(content().string(not(containsString("Efua"))));
        mockMvc.perform(get("/api/v1/cabins/2")).andExpect(jsonPath("$.sleeps").value(4));

        // The seed booking can still be corrected.
        mockMvc.perform(putBooking(1, booking(2, "2026-12-20", "2026-12-23", 3)))
                .andExpect(status().isOk());
    }

    @Test
    void aCabinWithActiveBookingsCannotBeDeleted() throws Exception {
        mockMvc.perform(delete("/api/v1/cabins/2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Cabin 2 has active bookings and cannot be deleted"));
        mockMvc.perform(get("/api/v1/cabins/2")).andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/bookings/1")).andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/cabins/2")).andExpect(status().isNoContent());
    }
}
