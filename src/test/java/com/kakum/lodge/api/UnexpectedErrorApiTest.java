package com.kakum.lodge.api;

import com.kakum.lodge.controller.BookingController;
import com.kakum.lodge.service.BookingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A bug inside the application becomes a generic 500 in the ApiError shape, without leaking internal details.
 * A web slice: only the booking controller and the exception handler are loaded, with a mocked service, so the
 * mock lives in this test's own small context and cannot affect any other test.
 */
@WebMvcTest(BookingController.class)
class UnexpectedErrorApiTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BookingService bookingService;

    @Test
    void anUnexpectedExceptionIsAGeneric500ApiErrorThatHidesItsDetails() throws Exception {
        when(bookingService.get(anyLong()))
                .thenThrow(new IllegalStateException("internal detail: connection pool exhausted at db-7"));

        mockMvc.perform(get("/api/v1/bookings/1"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.error").value("Internal Server Error"))
                .andExpect(jsonPath("$.message").value("Unexpected error; please try again later"))
                .andExpect(jsonPath("$.fields").isMap())
                .andExpect(content().string(not(containsString("db-7"))))
                .andExpect(content().string(not(containsString("IllegalStateException"))));
    }
}
