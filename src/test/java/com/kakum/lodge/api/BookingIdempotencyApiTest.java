package com.kakum.lodge.api;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static com.kakum.lodge.support.BookingJson.booking;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class BookingIdempotencyApiTest {

    private static final String BODY = booking(3, "2027-02-01", "2027-02-04", 2);

    @Autowired
    private MockMvc mockMvc;

    private static MockHttpServletRequestBuilder postWithKey(String key, String body) {
        return post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", key).content(body);
    }

    @Test
    void aRepeatedRequestReplaysTheOriginal201ResponseAndCreatesNothing() throws Exception {
        MvcResult first = mockMvc.perform(postWithKey("abc-123", BODY))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andReturn();

        MvcResult replay = mockMvc.perform(postWithKey("abc-123", BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn();

        assertThat(replay.getResponse().getHeader("Location")).isEqualTo(first.getResponse().getHeader("Location"))
                .endsWith("/api/v1/bookings/3");
        assertThat(replay.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());

        mockMvc.perform(get("/api/v1/bookings")).andExpect(jsonPath("$.length()").value(3));
        mockMvc.perform(get("/api/v1/bookings/3/history")).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void theReplayIsTheOriginalResponseEvenAfterTheBookingChanged() throws Exception {
        String original = mockMvc.perform(postWithKey("abc-123", BODY)).andReturn().getResponse().getContentAsString();
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/bookings/3")
                        .contentType(MediaType.APPLICATION_JSON).content(booking(3, "2027-02-01", "2027-02-05", 2)))
                .andExpect(status().isOk());

        String replay = mockMvc.perform(postWithKey("abc-123", BODY))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(replay).isEqualTo(original);
    }

    @Test
    void theSameKeyWithADifferentPayloadIs409() throws Exception {
        mockMvc.perform(postWithKey("abc-123", BODY)).andExpect(status().isCreated());

        mockMvc.perform(postWithKey("abc-123", booking(3, "2027-02-01", "2027-02-04", 3)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Idempotency-Key has already been used with a different request"));

        mockMvc.perform(get("/api/v1/bookings")).andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void jsonFormattingDoesNotMakeAPayloadDifferent() throws Exception {
        mockMvc.perform(postWithKey("abc-123", BODY)).andExpect(status().isCreated());
        String reordered = """
                { "phone":"0244000111", "guestName":"Abena Boateng", "guests":2,
                  "checkOut":"2027-02-04", "checkIn":"2027-02-01", "cabinId":3 }""";
        mockMvc.perform(postWithKey("abc-123", reordered))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"));
    }

    @Test
    void blankAndOverlongKeysAreRejectedWith400() throws Exception {
        mockMvc.perform(postWithKey("   ", BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields['Idempotency-Key']").exists());
        mockMvc.perform(postWithKey("k".repeat(256), BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields['Idempotency-Key']").exists());
        mockMvc.perform(postWithKey("k".repeat(255), BODY)).andExpect(status().isCreated());
    }

    @Test
    void aFailedRequestDoesNotReserveTheKey() throws Exception {
        mockMvc.perform(postWithKey("retry-me", booking(99, "2027-02-01", "2027-02-04", 2)))
                .andExpect(status().isNotFound());
        mockMvc.perform(postWithKey("retry-me", booking(2, "2026-12-21", "2026-12-22", 2)))
                .andExpect(status().isConflict());

        mockMvc.perform(postWithKey("retry-me", BODY))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"));
    }

    @Test
    void withoutAKeyEveryRequestIsIndependentAsBefore() throws Exception {
        String first = mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<Integer>read(first, "$.id")).isEqualTo(3);

        // A plain retry is not replayed; the overlap rule stops it from double-booking the cabin.
        mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/bookings")).andExpect(jsonPath("$.length()").value(3));
    }
}
