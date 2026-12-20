package com.kakum.lodge.web;

import java.time.Instant;
import java.util.Map;

/**
 * The body of every error response. {@code fields} names the offending request fields, for example
 * {@code {"guestName": "must be at most 100 characters"}}, and is empty when no single field is at fault.
 */
public record ApiError(Instant timestamp, int status, String error, String message, Map<String, String> fields) {}
