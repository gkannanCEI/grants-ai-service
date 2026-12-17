package com.example.agent.exception;

/**
 * The caller asked for a document version that already exists for the same document
 * (same applicationId, documentType and title). Caught by
 * {@link com.example.agent.web.GlobalExceptionHandler} → HTTP 409.
 */
public class VersionConflictException extends RuntimeException {
    public VersionConflictException(String message) {
        super(message);
    }
}
