package com.kakum.lodge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Every endpoint is under /api/v1; the unversioned paths and other versions do not exist. */
@SpringBootTest
@AutoConfigureMockMvc
class ApiVersioningTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void everyResourceIsServedUnderVersionOne() throws Exception {
        mockMvc.perform(get("/api/v1/cabins")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
        mockMvc.perform(get("/api/v1/bookings/1")).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(1));
        mockMvc.perform(get("/api/v1/bookings/1/history")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/cabins/available")
                        .param("checkIn", "2027-01-08").param("checkOut", "2027-01-11").param("guests", "2"))
                .andExpect(status().isOk());
    }

    @Test
    void theUnversionedPathsAndUnknownVersionsAreNotFound() throws Exception {
        mockMvc.perform(get("/api/cabins")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/bookings/1")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v2/cabins")).andExpect(status().isNotFound());
    }

    @Test
    void theOpenApiDocumentListsTheVersionOnePaths() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/cabins']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/bookings/{id}/history']").exists())
                .andExpect(jsonPath("$.paths['/api/cabins']").doesNotExist());
    }
}
