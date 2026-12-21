package com.kakum.lodge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import static com.kakum.lodge.support.BookingJson.booking;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class BookingHistoryAndPricingApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void seededBookingsReportNightsAndTheirAgreedPrice() throws Exception {
        mockMvc.perform(get("/api/v1/bookings"))
                .andExpect(jsonPath("$[0].nights").value(3))
                .andExpect(jsonPath("$[0].totalPrice").value(2700.00))
                .andExpect(jsonPath("$[1].nights").value(2))
                .andExpect(jsonPath("$[1].totalPrice").value(1300.00));
    }

    @Test
    void aNewBookingIsPricedAndKeepsItsPriceWhenTheCabinRateChanges() throws Exception {
        mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(booking(3, "2027-01-08", "2027-01-11", 5)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.nights").value(3))
                .andExpect(jsonPath("$.totalPrice").value(3600.00));

        mockMvc.perform(put("/api/v1/cabins/3").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Forest Family\",\"sleeps\":6,\"nightlyRate\":1500.00}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/bookings/3")).andExpect(jsonPath("$.totalPrice").value(3600.00));
        mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(booking(3, "2027-01-11", "2027-01-13", 2)))
                .andExpect(jsonPath("$.totalPrice").value(3000.00));
    }

    @Test
    void updatingGuestDetailsKeepsThePriceButChangingDatesReprices() throws Exception {
        mockMvc.perform(put("/api/v1/cabins/2").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Riverside\",\"sleeps\":4,\"nightlyRate\":1000.00}"));

        mockMvc.perform(put("/api/v1/bookings/1").contentType(MediaType.APPLICATION_JSON)
                        .content(booking(2, "2026-12-20", "2026-12-23", 4, "Efua Sarpong", "0200000001")))
                .andExpect(jsonPath("$.totalPrice").value(2700.00));

        mockMvc.perform(put("/api/v1/bookings/1").contentType(MediaType.APPLICATION_JSON)
                        .content(booking(2, "2026-12-20", "2026-12-22", 4, "Efua Sarpong", "0200000001")))
                .andExpect(jsonPath("$.nights").value(2))
                .andExpect(jsonPath("$.totalPrice").value(2000.00));
    }

    @Test
    void historyRecordsCreationUpdateAndCancellationOldestFirst() throws Exception {
        mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON)
                .content(booking(3, "2027-01-08", "2027-01-11", 2))).andExpect(status().isCreated());
        mockMvc.perform(put("/api/v1/bookings/3").contentType(MediaType.APPLICATION_JSON)
                .content(booking(3, "2027-01-08", "2027-01-11", 4))).andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/bookings/3")).andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/bookings/3")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/bookings/3/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].type").value("CREATED"))
                .andExpect(jsonPath("$[0].bookingId").value(3))
                .andExpect(jsonPath("$[0].before").value(nullValue()))
                .andExpect(jsonPath("$[0].after.guests").value(2))
                .andExpect(jsonPath("$[1].type").value("UPDATED"))
                .andExpect(jsonPath("$[1].before.guests").value(2))
                .andExpect(jsonPath("$[1].after.guests").value(4))
                .andExpect(jsonPath("$[2].type").value("CANCELLED"))
                .andExpect(jsonPath("$[2].before.guests").value(4))
                .andExpect(jsonPath("$[2].after").value(nullValue()))
                .andExpect(jsonPath("$[0].occurredAt").exists())
                .andExpect(jsonPath("$[0].eventId").isNumber());
    }

    @Test
    void cancellingASeededBookingPreservesItsLastValues() throws Exception {
        mockMvc.perform(delete("/api/v1/bookings/1")).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/bookings")).andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(get("/api/v1/bookings/1/history"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].before.guestName").value("Efua Sarpong"))
                .andExpect(jsonPath("$[0].before.totalPrice").value(2700.00));
    }

    @Test
    void historyIsEmptyForUnchangedSeedsAnd404ForUnknownIds() throws Exception {
        mockMvc.perform(get("/api/v1/bookings/2/history")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get("/api/v1/bookings/999/history"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Booking 999 not found"));
    }

    @Test
    void aRejectedUpdateAddsNoHistory() throws Exception {
        mockMvc.perform(put("/api/v1/bookings/2").contentType(MediaType.APPLICATION_JSON)
                .content(booking(2, "2026-12-21", "2026-12-22", 2))).andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/bookings/2/history")).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void historyMasksThePhoneNumberWhileTheBookingItselfShowsItInFull() throws Exception {
        mockMvc.perform(put("/api/v1/bookings/2").contentType(MediaType.APPLICATION_JSON)
                        .content(booking(1, "2026-12-27", "2026-12-29", 1, "Kwame Owusu", "0201234567")))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/bookings/2/history"))
                .andExpect(jsonPath("$[0].before.phone").value("******4567"))
                .andExpect(jsonPath("$[0].after.phone").value("******4567"))
                .andExpect(jsonPath("$[0].after.guestName").value("Kwame Owusu"));
        mockMvc.perform(get("/api/v1/bookings/2")).andExpect(jsonPath("$.phone").value("0201234567"));
    }
}
