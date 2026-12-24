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
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Length limits on free text and whole-cent money, at and just over each boundary. */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class InputLimitsApiTest {

    @Autowired
    private MockMvc mockMvc;

    private ResultActions postBooking(String name, String phone) throws Exception {
        return mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON)
                .content(booking(3, "2027-06-01", "2027-06-03", 2, name, phone)));
    }

    private ResultActions postCabin(String name, String rate) throws Exception {
        return mockMvc.perform(post("/api/v1/cabins").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\",\"sleeps\":2,\"nightlyRate\":" + rate + "}"));
    }

    @Test
    void guestNameAndPhoneAreAcceptedUpToTheirLimits() throws Exception {
        postBooking("a".repeat(100), "1".repeat(30)).andExpect(status().isCreated());
    }

    @Test
    void anOverlongGuestNameOrPhoneIs400NamingTheFieldAndStoresNothing() throws Exception {
        postBooking("a".repeat(101), "0241234567")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid request"))
                .andExpect(jsonPath("$.fields.guestName").value("must be at most 100 characters"));
        postBooking("Ama Mensah", "1".repeat(31))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.phone").value("must be at most 30 characters"));
        mockMvc.perform(get("/api/v1/bookings")).andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void aCabinNameIsLimitedTo100Characters() throws Exception {
        postCabin("c".repeat(100), "800.00").andExpect(status().isCreated());
        postCabin("c".repeat(101), "800.00")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.name").value("must be at most 100 characters"));
    }

    @Test
    void aNullCharacterInANameIs400AndStoresNothing() throws Exception {
        postBooking("Ama\\u0000", "0241234567")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.guestName").value("must not contain a null character"));
        postCabin("Treetop\\u0000", "800.00")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.name").value("must not contain a null character"));
        mockMvc.perform(get("/api/v1/bookings")).andExpect(jsonPath("$", hasSize(2)));
        mockMvc.perform(get("/api/v1/cabins")).andExpect(jsonPath("$", hasSize(3)));
    }

    @Test
    void aNameMayHoldAnyOtherCharacter() throws Exception {
        postBooking("Ama\\nM\u025bnsah \ud83c\udf34", "0241234567")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.guestName").value("Ama\nM\u025bnsah \ud83c\udf34"));
    }

    @Test
    void aDecimalInAWholeNumberFieldIs400AndStoresNothing() throws Exception {
        String valid = booking(3, "2027-06-01", "2027-06-03", 2, "Ama Mensah", "0241234567");
        for (String field : new String[]{"guests", "cabinId"}) {
            String decimal = valid.replaceFirst("(\"" + field + "\"\\s*:\\s*\\d+)", "$1.7");
            assertThat(decimal).isNotEqualTo(valid);
            mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content(decimal))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fields." + field).value("invalid or missing value"));
        }
        mockMvc.perform(post("/api/v1/cabins").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Treetop\",\"sleeps\":1.9,\"nightlyRate\":800}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.sleeps").value("invalid or missing value"));
        mockMvc.perform(get("/api/v1/bookings")).andExpect(jsonPath("$", hasSize(2)));
        mockMvc.perform(get("/api/v1/cabins")).andExpect(jsonPath("$", hasSize(3)));
    }

    @Test
    void aNightlyRateMustBeInWholeCents() throws Exception {
        postCabin("Treetop", "800.5").andExpect(status().isCreated());
        postCabin("Treetop", "100.005")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.nightlyRate").value("must have at most 2 decimal places and 7 whole digits"));
        mockMvc.perform(put("/api/v1/cabins/3").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Forest Family\",\"sleeps\":6,\"nightlyRate\":1200.999}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.nightlyRate").exists());
    }

    @Test
    void aPhoneNumberMayOnlyHoldDigitsSpacesAndSeparators() throws Exception {
        postBooking("Ama Mensah", "+233 (0)24 123-4567").andExpect(status().isCreated());
        postBooking("Ama Mensah", "call me after 6pm")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.phone").value("must contain only digits, spaces and + ( ) - . /"));
        postBooking("Ama Mensah", "<script>")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.phone").exists());
    }

    @Test
    void aNightlyRateMustBeGreaterThanZero() throws Exception {
        postCabin("Free", "0")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.nightlyRate").value("must be greater than 0"));
        postCabin("Cheap", "0.01").andExpect(status().isCreated());
    }

    @Test
    void nightlyRatesAreAlwaysReturnedWithTwoDecimalPlaces() throws Exception {
        postCabin("Half", "800.5")
                .andExpect(status().isCreated())
                .andExpect(content().string(containsString("\"nightlyRate\":800.50")));
        postCabin("Whole", "800")
                .andExpect(status().isCreated())
                .andExpect(content().string(containsString("\"nightlyRate\":800.00")));
        mockMvc.perform(put("/api/v1/cabins/1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Canopy\",\"sleeps\":2,\"nightlyRate\":700}"))
                .andExpect(content().string(containsString("\"nightlyRate\":700.00")));
        mockMvc.perform(get("/api/v1/cabins/4")).andExpect(content().string(containsString("\"nightlyRate\":800.50")));
    }
}
