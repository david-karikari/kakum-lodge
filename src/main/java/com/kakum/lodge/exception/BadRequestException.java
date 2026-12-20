package com.kakum.lodge.exception;

import java.util.Map;

public class BadRequestException extends RuntimeException {

    private final Map<String, String> fields;

    public BadRequestException(String message) { this(message, Map.of()); }

    /**
     * @param fields field name → message for the {@code fields} part of the error response
     * @throws IllegalArgumentException if {@code fields} is null or holds a null name or message, which is a
     *         programming error: the 400 would otherwise turn into an unexplained 500 later
     */
    public BadRequestException(String message, Map<String, String> fields) {
        super(message);
        if (fields == null) {
            throw new IllegalArgumentException("fields must not be null; use Map.of() for none");
        }
        fields.forEach((name, error) -> {
            if (name == null || error == null) {
                throw new IllegalArgumentException("fields must not contain a null name or message: " + name + "=" + error);
            }
        });
        this.fields = Map.copyOf(fields);
    }

    /** Field-level details for the {@code fields} part of the error response; empty when none. */
    public Map<String, String> getFields() { return fields; }
}
