package com.example.agent.web;

import com.example.agent.exception.AgentException;
import com.example.agent.exception.InvalidRequestException;
import com.example.agent.exception.ToolExecutionException;
import com.example.agent.exception.VectorStoreException;
import com.example.agent.exception.VersionConflictException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.stream.Collectors;

/**
 * Centralised exception handling — maps all agent exceptions to consistent
 * {@link ErrorResponse} HTTP payloads.
 *
 *   Validation errors        → 400 Bad Request
 *   NoResourceFoundException → 404 Not Found
 *   ToolExecutionException   → 422 Unprocessable Entity
 *   VectorStoreException     → 503 Service Unavailable
 *   AgentException           → 500 Internal Server Error
 *   Uncaught exceptions      → 500 Internal Server Error
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(
            MethodArgumentNotValidException ex, HttpServletRequest req) {

        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining(", "));

        log.warn("Validation failed [{}]: {}", req.getRequestURI(), detail);
        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(400, "Validation Failed", detail, req.getRequestURI()));
    }

    @ExceptionHandler(VersionConflictException.class)
    public ResponseEntity<ErrorResponse> handleVersionConflict(
            VersionConflictException ex, HttpServletRequest req) {

        log.warn("Version conflict [{}]: {}", req.getRequestURI(), ex.getMessage());
        return ResponseEntity.status(409)
                .body(ErrorResponse.of(409, "Conflict", ex.getMessage(), req.getRequestURI()));
    }

    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ErrorResponse> handleInvalidRequest(
            InvalidRequestException ex, HttpServletRequest req) {

        log.warn("Invalid request [{}]: {}", req.getRequestURI(), ex.getMessage());
        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(400, "Validation Failed", ex.getMessage(), req.getRequestURI()));
    }

    /** A request parameter could not be converted (e.g. extractKnowledgeObjects=maybe). */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, HttpServletRequest req) {

        String expected = ex.getRequiredType() != null ? ex.getRequiredType().getSimpleName() : "a valid value";
        String detail = "Parameter '" + ex.getName() + "' must be " + expected;
        log.warn("Bad parameter [{}]: {}", req.getRequestURI(), detail);
        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(400, "Validation Failed", detail, req.getRequestURI()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResourceFound(
            NoResourceFoundException ex, HttpServletRequest req) {

        // These are almost always external probes (e.g. HP printer / device-discovery
        // scanners hitting /DevMgmt/DiscoveryTree.xml, favicon requests, bots). They are
        // not app errors — keep them out of normal logs. Only trace-log API paths.
        String uri = req.getRequestURI();
        if (uri != null && uri.startsWith("/api")) {
            log.trace("No static resource for [{}]", uri);
        }
        return ResponseEntity.status(404)
                .body(ErrorResponse.of(404, "Not Found", "No static resource found", uri));
    }

    @ExceptionHandler(ToolExecutionException.class)
    public ResponseEntity<ErrorResponse> handleToolExecution(
            ToolExecutionException ex, HttpServletRequest req) {

        log.error("Tool execution failed [tool={}]: {}", ex.getToolName(), ex.getMessage(), ex);
        return ResponseEntity.unprocessableEntity()
                .body(ErrorResponse.of(422, "Tool Execution Failed", ex.getMessage(), req.getRequestURI()));
    }

    @ExceptionHandler(VectorStoreException.class)
    public ResponseEntity<ErrorResponse> handleVectorStore(
            VectorStoreException ex, HttpServletRequest req) {

        log.error("Vector store error [{}]: {}", req.getRequestURI(), ex.getMessage(), ex);
        return ResponseEntity.status(503)
                .body(ErrorResponse.of(503, "Vector Store Unavailable", ex.getMessage(), req.getRequestURI()));
    }

    @ExceptionHandler(AgentException.class)
    public ResponseEntity<ErrorResponse> handleAgent(
            AgentException ex, HttpServletRequest req) {

        log.error("Agent error [{}]: {}", req.getRequestURI(), ex.getMessage(), ex);
        return ResponseEntity.internalServerError()
                .body(ErrorResponse.of(500, "Agent Error", ex.getMessage(), req.getRequestURI()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGeneric(
            Exception ex, HttpServletRequest req) {

        log.error("Unhandled exception [{}]: {}", req.getRequestURI(), ex.getMessage(), ex);
        return ResponseEntity.internalServerError()
                .body(ErrorResponse.of(500, "Internal Server Error", "An unexpected error occurred", req.getRequestURI()));
    }
}
