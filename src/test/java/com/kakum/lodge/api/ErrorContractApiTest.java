package com.kakum.lodge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Request-level errors return the ApiError shape. All requests here are rejected, so no state changes. */
@SpringBootTest
@AutoConfigureMockMvc
class ErrorContractApiTest {

    @Autowired
    private MockMvc mockMvc;

    private static void expectApiError(ResultActions result, int status, String message) throws Exception {
        result.andExpect(status().is(status))
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.error").exists())
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.fields").isMap());
    }

    @Test
    void malformedJsonIs400ApiError() throws Exception {
        expectApiError(mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content("{\"cabinId\":")),
                400, "Malformed request body");
    }

    @Test
    void anUnparseableDateNamesTheField() throws Exception {
        var result = mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"cabinId":1,"checkIn":"01/03/2027","checkOut":"2027-03-02","guests":1,"guestName":"X","phone":"1"}"""));
        expectApiError(result, 400, "Malformed request body");
        result.andExpect(jsonPath("$.fields.checkIn").exists());
    }

    @Test
    void nullForANumberNamesTheField() throws Exception {
        var result = mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"cabinId":1,"checkIn":"2027-03-01","checkOut":"2027-03-02","guests":null,"guestName":"X","phone":"1"}"""));
        expectApiError(result, 400, "Invalid request");
        result.andExpect(jsonPath("$.fields.guests").value("must not be null"));
    }

    @Test
    void anEmptyBookingBodyNamesEveryMissingField() throws Exception {
        var result = mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.APPLICATION_JSON).content("{}"));
        expectApiError(result, 400, "Invalid request");
        result.andExpect(jsonPath("$.fields.cabinId").value("must not be null"))
                .andExpect(jsonPath("$.fields.checkIn").value("must not be null"))
                .andExpect(jsonPath("$.fields.checkOut").value("must not be null"))
                .andExpect(jsonPath("$.fields.guests").value("must not be null"))
                .andExpect(jsonPath("$.fields.guestName").exists())
                .andExpect(jsonPath("$.fields.phone").exists());
    }

    @Test
    void anEmptyCabinBodyNamesEveryMissingField() throws Exception {
        var result = mockMvc.perform(post("/api/v1/cabins").contentType(MediaType.APPLICATION_JSON).content("{}"));
        expectApiError(result, 400, "Invalid request");
        result.andExpect(jsonPath("$.fields.name").exists())
                .andExpect(jsonPath("$.fields.sleeps").value("must not be null"))
                .andExpect(jsonPath("$.fields.nightlyRate").exists());
    }

    @Test
    void aNonNumericPathIdIs400NamingTheParameter() throws Exception {
        var result = mockMvc.perform(get("/api/v1/bookings/abc"));
        expectApiError(result, 400, "Invalid request");
        result.andExpect(jsonPath("$.fields.id").value("must be a valid Long"));
    }

    @Test
    void aNonNumericQueryParameterIs400NamingTheParameter() throws Exception {
        var result = mockMvc.perform(get("/api/v1/bookings").param("cabinId", "two"));
        expectApiError(result, 400, "Invalid request");
        result.andExpect(jsonPath("$.fields.cabinId").exists());
    }

    @Test
    void existingValidation400And404AreUnchanged() throws Exception {
        expectApiError(mockMvc.perform(post("/api/v1/cabins").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\",\"sleeps\":0}")), 400, "Invalid request");
        expectApiError(mockMvc.perform(get("/api/v1/bookings/999")), 404, "Booking 999 not found");
        expectApiError(mockMvc.perform(get("/api/v1/cabins/999")), 404, "Cabin 999 not found");
        expectApiError(mockMvc.perform(put("/api/v1/cabins/999").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"X\",\"sleeps\":1,\"nightlyRate\":1}")), 404, "Cabin 999 not found");
        expectApiError(mockMvc.perform(delete("/api/v1/bookings/999")), 404, "Booking 999 not found");
    }

    @Test
    void anUnsupportedMethodIs405ApiErrorWithTheAllowHeader() throws Exception {
        var result = mockMvc.perform(patch("/api/v1/bookings/1"));
        expectApiError(result, 405, "Method PATCH is not supported for this URL");
        result.andExpect(jsonPath("$.error").value("Method Not Allowed"))
                .andExpect(header().string("Allow", containsString("PUT")))
                .andExpect(header().string("Allow", containsString("DELETE")));
    }

    @Test
    void anUnsupportedContentTypeIs415ApiErrorWithTheAcceptHeader() throws Exception {
        var result = mockMvc.perform(post("/api/v1/bookings").contentType(MediaType.TEXT_PLAIN).content("hello"));
        expectApiError(result, 415, "Content type 'text/plain' is not supported; send application/json");
        result.andExpect(header().string("Accept", containsString("application/json")));
    }

    @Test
    void aYamlBodyIs415BecauseTheApiOnlyAcceptsJson() throws Exception {
        var result = mockMvc.perform(post("/api/v1/bookings").contentType("application/yaml").content("""
                cabinId: 1
                checkIn: "2027-10-01"
                checkOut: "2027-10-02"
                guests: 1
                guestName: Ama
                phone: "1"
                """));
        expectApiError(result, 415, "Content type 'application/yaml' is not supported; send application/json");
        result.andExpect(header().string("Accept", "application/json"));
        mockMvc.perform(get("/api/v1/bookings")).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void askingForYamlIs406ApiErrorInJson() throws Exception {
        var result = mockMvc.perform(get("/api/v1/cabins").accept("application/yaml"));
        result.andExpect(status().isNotAcceptable())
                .andExpect(header().string("Content-Type", containsString("application/json")))
                .andExpect(jsonPath("$.status").value(406))
                .andExpect(jsonPath("$.error").value("Not Acceptable"))
                .andExpect(jsonPath("$.fields").isMap());
    }

    @Test
    void anUnknownUrlIs404ApiError() throws Exception {
        expectApiError(mockMvc.perform(get("/api/v1/nope")), 404, "No endpoint GET /api/v1/nope");
    }
}
