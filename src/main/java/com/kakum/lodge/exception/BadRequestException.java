package com.kakum.lodge.exception;

import java.util.Map;

public class BadRequestException extends RuntimeException {

    private final Map<String, String> fields;

    public BadRequestException(String message) { this(message, Map.of()); }

    /** @param fields field name → message; a null map, name or message is rejected here rather than as a 500 later */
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

    public Map<String, String> getFields() { return fields; }
}
