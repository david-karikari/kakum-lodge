package com.kakum.lodge.exception;

/** A valid request that clashes with the current state, such as an overlapping booking (HTTP 409). */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) { super(message); }
}
