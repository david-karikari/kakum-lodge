package com.kakum.lodge.exception;

/**
 * The request is valid on its own but clashes with the current state of the system,
 * for example an overlapping booking or a reused idempotency key. Mapped to HTTP 409.
 */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) { super(message); }
}
