package com.kakum.lodge.mapper;

import com.kakum.lodge.dto.BookingEventResponse;
import com.kakum.lodge.model.Booking;
import com.kakum.lodge.model.BookingEvent;
import com.kakum.lodge.model.BookingEventType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class BookingMapperTest {

    private final Booking booking = new Booking(7L, 2L, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 4),
            2, "Ama Mensah", "0241234567", new BigDecimal("2700.00"));

    @Test
    void aResponseShowsTheFullBookingWithItsNumberOfNights() {
        var response = BookingMapper.toResponse(booking);
        assertThat(response.id()).isEqualTo(7L);
        assertThat(response.phone()).isEqualTo("0241234567");
        assertThat(response.nights()).isEqualTo(3);
        assertThat(response.totalPrice()).isEqualTo(new BigDecimal("2700.00"));
    }

    @Test
    void historySnapshotsMaskThePhoneButKeepEverythingElse() {
        BookingEventResponse event = BookingMapper.toEventResponse(
                new BookingEvent(1L, 7L, BookingEventType.CREATED, Instant.EPOCH, null, booking));
        assertThat(event.before()).isNull();
        assertThat(event.after().phone()).isEqualTo("******4567");
        assertThat(event.after().guestName()).isEqualTo("Ama Mensah");
    }

    @Test
    void masksAllButTheLastFourCharactersAndShortValuesCompletely() {
        assertThat(BookingMapper.maskPhone("+233 24 123 4567")).isEqualTo("************4567");
        assertThat(BookingMapper.maskPhone("12345")).isEqualTo("*2345");
        assertThat(BookingMapper.maskPhone("1234")).isEqualTo("****");
    }
}
