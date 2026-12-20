package com.kakum.lodge.exception;

import java.util.Map;

public class BadRequestException extends RuntimeException {

    private final Map<String, String> fields;

    public BadRequestException(String message) { this(message, Map.of()); }

    public BadRequestException(String message, Map<String, String> fields) {
        super(message);
        this.fields = Map.copyOf(fields);
    }

    /** Field-level details for the {@code fields} part of the error response; empty when none. */
    public Map<String, String> getFields() { return fields; }
}
