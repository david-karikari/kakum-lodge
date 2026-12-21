package com.kakum.lodge.web;

import java.time.Instant;
import java.util.Map;

/** The body of every error response; {@code fields} maps each offending request field to its message. */
public record ApiError(Instant timestamp, int status, String error, String message, Map<String, String> fields) {}
