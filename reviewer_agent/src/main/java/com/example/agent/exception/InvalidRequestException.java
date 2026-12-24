package com.example.agent.exception;

/**
 * The caller sent a request that failed validation (bad enum value, field too long, ...).
 * Caught by {@link com.example.agent.web.GlobalExceptionHandler} → HTTP 400.
 *
 * Distinct from {@link AgentException} (HTTP 500) so a client mistake is never
 * reported as a server failure.
 */
public class InvalidRequestException extends RuntimeException {
    public InvalidRequestException(String message) {
        super(message);
    }
}
