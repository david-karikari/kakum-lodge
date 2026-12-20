package com.kakum.lodge.exception;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BadRequestExceptionTest {

    @Test
    void keepsAnImmutableCopyOfTheFields() {
        Map<String, String> fields = new HashMap<>(Map.of("guests", "must be at least 1"));
        BadRequestException e = new BadRequestException("Invalid request", fields);
        fields.put("phone", "added later");

        assertThat(e.getFields()).containsExactly(Map.entry("guests", "must be at least 1"));
        assertThatThrownBy(() -> e.getFields().put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aNullFieldMessageIsRejectedWithAClearMessage() {
        Map<String, String> fields = new HashMap<>();
        fields.put("guests", null);

        assertThatThrownBy(() -> new BadRequestException("Invalid request", fields))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("fields must not contain a null name or message: guests=null");
    }

    @Test
    void aNullFieldNameOrMapIsRejected() {
        Map<String, String> fields = new HashMap<>();
        fields.put(null, "must be set");

        assertThatThrownBy(() -> new BadRequestException("Invalid request", fields))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BadRequestException("Invalid request", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("fields must not be null; use Map.of() for none");
    }
}
