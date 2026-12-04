package ru.hgd.sdlc.worker.http;

import java.nio.file.InvalidPathException;
import java.time.Instant;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import ru.hgd.sdlc.worker.domain.LabException;

/**
 * Handles worker-controller domain errors and invalid requests. Other exceptions continue through
 * Spring MVC's standard resolvers and Spring Boot's error endpoint. Invalid request binding
 * normally produces HTTP 400, while an unhandled application or database failure produces HTTP 500.
 * Authentication is checked earlier by LabAuthenticationFilterAdapter and can return HTTP 401.
 */
@RestControllerAdvice
public class LabErrorHandlerAdapter {
    /** Returns the status and the product API's error envelope. */
    @ExceptionHandler(LabException.class)
    ResponseEntity<ErrorResponse> lab(LabException failure) {
        String code = switch (failure.status()) {
            case 400 -> "validation_error";
            case 404 -> "not_found";
            case 409 -> "conflict";
            case 413 -> "payload_too_large";
            case 503 -> "service_unavailable";
            default -> "request_failed";
        };
        return ResponseEntity.status(failure.status()).body(ErrorResponse.of(code, failure.getMessage()));
    }

    /** Rejects malformed filesystem paths as HTTP 400 without exposing platform-specific path details. */
    @ExceptionHandler(InvalidPathException.class)
    ResponseEntity<ErrorResponse> invalidPath() {
        return ResponseEntity.badRequest().body(ErrorResponse.of("validation_error", "Invalid file path"));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    ResponseEntity<ErrorResponse> malformedRequest() {
        return ResponseEntity.badRequest().body(ErrorResponse.of("validation_error", "Malformed request body or parameter"));
    }

    public record ErrorResponse(String status, ErrorBody error, Meta meta) {
        static ErrorResponse of(String code, String message) {
            return new ErrorResponse("error", new ErrorBody(code, message), new Meta(Instant.now()));
        }
    }

    public record ErrorBody(String code, String message) {}
    public record Meta(Instant timestamp) {}
}
