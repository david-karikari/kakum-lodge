package com.kakum.lodge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static com.kakum.lodge.support.BookingJson.booking;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code GET /api/v1/cabins/available} over HTTP: the happy path, every error path, and consistency with booking. */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class CabinAvailabilityApiTest {

    @Autowired
    private MockMvc mockMvc;

    private ResultActions search(String query) throws Exception {
        return mockMvc.perform(get("/api/v1/cabins/available" + query));
    }

    private static void expectApiError(ResultActions result, String message) throws Exception {
        result.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    void listsFreeCabinsLargeEnoughForTheParty() throws Exception {
        search("?checkIn=2027-01-08&checkOut=2027-01-11&guests=4")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].cabinId").value(2))
                .andExpect(jsonPath("$[0].name").value("Riverside"))
                .andExpect(jsonPath("$[0].sleeps").value(4))
                .andExpect(jsonPath("$[0].nights").value(3))
                .andExpect(jsonPath("$[0].totalPrice").value(2700.00))
                .andExpect(jsonPath("$[1].cabinId").value(3))
                .andExpect(jsonPath("$[1].totalPrice").value(3600.00));
    }

    @Test
    void guestsDefaultsToOneAndABookedCabinIsLeftOut() throws Exception {
        // Seed booking 1 holds cabin 2 for 2026-12-20..23.
        search("?checkIn=2026-12-21&checkOut=2026-12-22")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].cabinId", org.hamcrest.Matchers.contains(1, 3)));
    }

    @Test
    void anEmptyResultIs200WithAnEmptyList() throws Exception {
        search("?checkIn=2027-01-08&checkOut=2027-01-11&guests=7")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void theQuotedCabinCanBeBookedAtTheQuotedPriceAndThenDisappearsFromTheSearch() throws Exception {
        search("?checkIn=2027-03-01&checkOut=2027-03-03&guests=2").andExpect(jsonPath("$[0].cabinId").value(1))
                .andExpect(jsonPath("$[0].totalPrice").value(1300.00));

        mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(booking(1, "2027-03-01", "2027-03-03", 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalPrice").value(1300.00));

        search("?checkIn=2027-03-01&checkOut=2027-03-03&guests=2")
                .andExpect(jsonPath("$[*].cabinId", org.hamcrest.Matchers.contains(2, 3)));
    }

    @Test
    void aMissingDateIs400InTheApiErrorShape() throws Exception {
        expectApiError(search("?checkOut=2027-01-11"), "Invalid request");
        search("?checkOut=2027-01-11").andExpect(jsonPath("$.fields.checkIn").value("is required"));
        search("?checkIn=2027-01-08").andExpect(jsonPath("$.fields.checkOut").value("is required"));
    }

    @Test
    void anUnreadableDateOrGuestCountIs400WithTheFieldNamed() throws Exception {
        expectApiError(search("?checkIn=08-01-2027&checkOut=2027-01-11"), "Invalid request");
        search("?checkIn=08-01-2027&checkOut=2027-01-11")
                .andExpect(jsonPath("$.fields.checkIn").value("must be a date in YYYY-MM-DD format"));
        search("?checkIn=2027-01-08&checkOut=2027-01-11&guests=two")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.guests").exists());
    }

    @Test
    void invalidStaysAndPartySizesAre400() throws Exception {
        expectApiError(search("?checkIn=2027-01-11&checkOut=2027-01-08"), "Check-out must be after check-in");
        search("?checkIn=2027-01-11&checkOut=2027-01-08")
                .andExpect(jsonPath("$.fields.checkOut").value("must be after check-in"));
        expectApiError(search("?checkIn=2027-01-01&checkOut=2028-01-02"), "Stay is too long");
        expectApiError(search("?checkIn=2027-01-08&checkOut=2027-01-11&guests=0"), "Invalid request");
        search("?checkIn=2027-01-08&checkOut=2027-01-11&guests=0")
                .andExpect(jsonPath("$.fields.guests").value("must be at least 1"));
    }

    @Test
    void theNewPathDoesNotShadowTheExistingCabinEndpoints() throws Exception {
        mockMvc.perform(get("/api/v1/cabins/3")).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(3));
        mockMvc.perform(get("/api/v1/cabins")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(3)));
    }

    @Test
    void availableIsMatchedAsALiteralPathNotAsACabinId() throws Exception {
        // Spring prefers the literal /api/v1/cabins/available over the pattern /api/v1/cabins/{id}, so "available"
        // is never parsed as an id: the request reaches the search and asks for its parameters.
        mockMvc.perform(get("/api/v1/cabins/available"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.checkIn").value("is required"))
                .andExpect(jsonPath("$.fields.id").doesNotExist());
    }
}
