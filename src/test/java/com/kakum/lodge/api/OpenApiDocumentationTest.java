package com.kakum.lodge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The published OpenAPI document describes the new behaviour, so clients can rely on it. */
@SpringBootTest
@AutoConfigureMockMvc
class OpenApiDocumentationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void documentsIdempotencyConflictsHistoryAndPricing() throws Exception {
        String create = "$.paths['/api/v1/bookings'].post";
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Kakum Lodge Cabins API"))
                .andExpect(jsonPath(create + ".operationId").value("createBooking"))
                .andExpect(jsonPath(create + ".parameters[*].name", hasItem("Idempotency-Key")))
                .andExpect(jsonPath(create + ".parameters[?(@.name == 'Idempotency-Key')].description",
                        hasItem(containsString("Keys are global, not per client"))))
                .andExpect(jsonPath(create + ".parameters[?(@.name == 'Idempotency-Key')].description",
                        hasItem(containsString("Stored in the database"))))
                .andExpect(jsonPath(create + ".requestBody.content.length()").value(1))
                .andExpect(jsonPath(create + ".requestBody.content['application/json']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/cabins'].get.responses['200'].content['application/json']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/cabins'].get.responses['200'].content['*/*']").doesNotExist())
                .andExpect(jsonPath(create + ".responses['201'].headers['Idempotent-Replayed']").exists())
                .andExpect(jsonPath(create + ".responses['201'].headers['Location']").exists())
                .andExpect(jsonPath(create + ".responses['409']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/bookings/{id}'].put.responses['409']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/bookings/{id}'].delete.responses['204']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/bookings/{id}'].delete.responses['409']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/bookings/{id}'].delete.responses['400']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/bookings/{id}'].put.responses['400']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/bookings/{id}/history'].get.responses['400']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/cabins/{id}'].get.responses['400']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/cabins/{id}'].delete.responses['400']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/bookings/{id}/history'].get.operationId").value("getBookingHistory"))
                .andExpect(jsonPath("$.components.schemas.BookingResponse.properties.nights").exists())
                .andExpect(jsonPath("$.components.schemas.BookingResponse.properties.totalPrice").exists())
                .andExpect(jsonPath("$.components.schemas.BookingEventResponse").exists())
                .andExpect(jsonPath("$.components.schemas.BookingRequest.properties.checkOut.description",
                        containsString("at most 365 nights")))
                .andExpect(jsonPath("$.components.schemas.BookingRequest.properties.guests.description",
                        containsString("sleeps")))
                .andExpect(jsonPath("$.components.schemas.ApiError").exists())
                .andExpect(jsonPath("$.paths['/api/v1/cabins/available'].get.operationId").value("findAvailableCabins"))
                .andExpect(jsonPath("$.paths['/api/v1/cabins/available'].get.parameters[*].name",
                        hasItem("checkIn")))
                .andExpect(jsonPath("$.paths['/api/v1/cabins/available'].get.responses['400']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/cabins/{id}'].put.responses['409']").exists())
                .andExpect(jsonPath("$.components.schemas.CabinAvailabilityResponse.properties.totalPrice").exists())
                .andExpect(jsonPath("$.components.schemas.BookingRequest.properties.guestName.maxLength").value(100))
                .andExpect(jsonPath("$.components.schemas.BookingRequest.properties.phone.maxLength").value(30))
                .andExpect(jsonPath("$.components.schemas.CabinRequest.properties.name.maxLength").value(100));
    }

    @Test
    void documentsHistorySnapshotsAsABookingOrNull() throws Exception {
        for (String field : new String[]{"before", "after"}) {
            String property = "$.components.schemas.BookingEventResponse.properties." + field;
            mockMvc.perform(get("/v3/api-docs"))
                    .andExpect(jsonPath(property + ".anyOf[0]['$ref']").value("#/components/schemas/BookingResponse"))
                    .andExpect(jsonPath(property + ".anyOf[1].type").value("null"))
                    .andExpect(jsonPath(property + ".type").doesNotExist())
                    .andExpect(jsonPath(property + "['$ref']").doesNotExist())
                    .andExpect(jsonPath(property + ".description").exists());
        }
    }
}
