package com.earhickenbick.gateway.bff.api;

import com.earhickenbick.gateway.bff.client.DownstreamConflictException;
import com.earhickenbick.gateway.bff.client.DownstreamNotFoundException;
import com.earhickenbick.gateway.bff.client.DownstreamUnavailableException;
import com.earhickenbick.gateway.bff.service.IdempotencyConflictException;
import com.earhickenbick.gateway.common.correlation.CorrelationHeaders;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

@RestControllerAdvice
public class GatewayExceptionHandler {

    @ExceptionHandler(DownstreamNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotFound(DownstreamNotFoundException ex) {
        ProblemDetail detail = problem(HttpStatus.NOT_FOUND, "Resource Not Found", ex.getMessage());
        detail.setProperty("downstream", ex.getDownstream());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(detail);
    }

    @ExceptionHandler(DownstreamConflictException.class)
    public ResponseEntity<ProblemDetail> handleDownstreamConflict(DownstreamConflictException ex) {
        ProblemDetail detail = problem(HttpStatus.CONFLICT, "Downstream Conflict", ex.getMessage());
        detail.setProperty("downstream", ex.getDownstream());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(detail);
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetail> handleIdempotencyConflict(IdempotencyConflictException ex) {
        ProblemDetail detail = problem(HttpStatus.CONFLICT, "Idempotency Key Conflict", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(detail);
    }

    @ExceptionHandler(DownstreamUnavailableException.class)
    public ResponseEntity<ProblemDetail> handleUnavailable(DownstreamUnavailableException ex) {
        ProblemDetail detail = problem(
                HttpStatus.SERVICE_UNAVAILABLE, "Gateway Dependency Unavailable", ex.getMessage());
        detail.setProperty("downstream", ex.getDownstream());
        detail.setProperty("reason", ex.getReason());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(detail);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleBadArgument(IllegalArgumentException ex) {
        ProblemDetail detail = problem(HttpStatus.BAD_REQUEST, "Invalid Request", ex.getMessage());
        return ResponseEntity.badRequest().body(detail);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .collect(Collectors.joining("; "));
        ProblemDetail detail = problem(HttpStatus.BAD_REQUEST, "Validation Failed", message);
        return ResponseEntity.badRequest().body(detail);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadable(HttpMessageNotReadableException ex) {
        ProblemDetail detail = problem(
                HttpStatus.BAD_REQUEST, "Malformed Payload", "Malformed JSON payload or unknown field");
        return ResponseEntity.badRequest().body(detail);
    }

    private ProblemDetail problem(HttpStatus status, String title, String message) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(status, message);
        detail.setTitle(title);
        String correlationId = MDC.get(CorrelationHeaders.MDC_KEY);
        if (correlationId != null && !correlationId.isBlank()) {
            detail.setProperty("correlationId", correlationId);
        }
        return detail;
    }
}
