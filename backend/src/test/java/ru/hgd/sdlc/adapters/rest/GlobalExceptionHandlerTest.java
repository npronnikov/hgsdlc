package ru.hgd.sdlc.adapters.rest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlobalExceptionHandlerTest {

    @Test
    void handleRunModelCatalogUnavailableReturnsServiceUnavailable() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleRunModel(RunModelException.catalogUnavailable());

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE", response.getBody().error().code());
        assertEquals("Coding agent model catalog is unavailable", response.getBody().error().message());
    }

    @Test
    void handleUnavailableRunModelReturnsBadRequest() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleRunModel(RunModelException.modelUnavailable("model-b"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("RUN_MODEL_UNAVAILABLE", response.getBody().error().code());
        assertEquals("Requested run model is unavailable: model-b", response.getBody().error().message());
    }

    @Test
    void handleStaleRunModelConfirmationReturnsConflict() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleRunModel(RunModelException.confirmationStale());

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("RUN_MODEL_CONFIRMATION_STALE", response.getBody().error().code());
    }

    @Test
    void handleUnhandledLogsErrorWithStackTrace() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ListAppender<ILoggingEvent> appender = attachAppender(GlobalExceptionHandler.class);

        ResponseEntity<ApiError> response = handler.handleUnhandled(new RuntimeException("boom"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("internal_error", response.getBody().error().code());
        assertTrue(appender.list.stream().anyMatch(event ->
                event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains("request_failed error_code=internal_error handler=global_exception")
                        && event.getThrowableProxy() != null
        ));
    }

    @Test
    void handleValidationMirrorsFullErrorListIntoDetails() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleValidation(
                new ValidationException("Duplicate node id: a", List.of("Duplicate node id: a", "Unreachable node: b")));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("validation_error", response.getBody().error().code());
        assertEquals("Duplicate node id: a", response.getBody().error().message(),
                "message stays the first error for existing consumers");
        assertEquals(List.of("Duplicate node id: a", "Unreachable node: b"),
                response.getBody().error().details().get("errors"));
    }

    @Test
    void handleValidationWithoutErrorListOmitsDetails() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleValidation(new ValidationException("title is required"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("validation_error", response.getBody().error().code());
        assertNull(response.getBody().error().details());
    }

    @Test
    void handleAcpProcessLimitReachedReturnsConflictWithSanitizedMessage() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleAcpProcessLimitReached(
                new AcpProcessLimitReachedException(
                        "ACP process limit reached: /tmp/secret-ws claude --api-key=SECRET",
                        Map.of("max_live_processes", 1, "live_processes", 1)
                )
        );

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("ACP_PROCESS_LIMIT_REACHED", response.getBody().error().code());
        String message = response.getBody().error().message();
        assertEquals("Server is at capacity. Please retry shortly.", message,
                "message must come from the ERROR_MESSAGES whitelist, never ex.getMessage()");
        assertFalse(message.contains("/tmp/secret-ws"),
                "409 body must not echo the temp workspace path");
        assertFalse(message.contains("SECRET"),
                "409 body must not echo credential text");
        assertFalse(message.contains("claude"),
                "409 body must not echo the launch command");
        assertEquals(1, response.getBody().error().details().get("max_live_processes"));
    }

    @Test
    void handleCapacityUnavailableReturnsServiceUnavailableWithSanitizedMessage() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleCapacityUnavailable(
                new CapacityUnavailableException(
                        "ACP capacity unavailable: /tmp/secret-ws claude --api-key=SECRET",
                        Map.of("max_live_processes", 1, "live_processes", 1)
                )
        );

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("ACP_CAPACITY_UNAVAILABLE", response.getBody().error().code());
        String message = response.getBody().error().message();
        assertEquals("Server is at capacity. Please retry shortly.", message,
                "message must come from the ERROR_MESSAGES whitelist, never ex.getMessage()");
        assertFalse(message.contains("/tmp/secret-ws"),
                "503 body must not echo the temp workspace path");
        assertFalse(message.contains("SECRET"),
                "503 body must not echo credential text");
        assertFalse(message.contains("claude"),
                "503 body must not echo the launch command");
        assertEquals(1, response.getBody().error().details().get("max_live_processes"));
    }

    @Test
    void handleAcpRuntimeSetsRetryAfterAndDropsCapacityInternals() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleAcpRuntime(new AcpRuntimeException(
                "ACP_ASSISTANT_BUSY",
                "A turn is already in progress",
                Map.of(
                        "retry_after_seconds", 2,
                        "max_sessions", 2,
                        "max_live_processes", 4,
                        "live_processes", 1
                )
        ));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertEquals("2", response.getHeaders().getFirst("Retry-After"),
                "retry_after_seconds must surface as the HTTP Retry-After header (#2)");
        assertNotNull(response.getBody());
        assertEquals("ACP_ASSISTANT_BUSY", response.getBody().error().code());
        Map<String, Object> details = response.getBody().error().details();
        assertNotNull(details, "the client-safe key must still be echoed");
        assertEquals(2, details.get("retry_after_seconds"));
        assertFalse(details.containsKey("live_processes"),
                "live_processes is a capacity internal and must not leak to the client");
        assertFalse(details.containsKey("max_live_processes"),
                "max_live_processes is a capacity internal and must not leak to the client");
        assertFalse(details.containsKey("max_sessions"),
                "max_sessions is a capacity internal and must not leak to the client");
    }

    @Test
    void handleAcpRuntimeRoutesMessageThroughWhitelistNotRawCause() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        // Raw message built from the cause — carries launch command / temp workspace / credential text.
        AcpRuntimeException leaky = new AcpRuntimeException(
                "ACP_ASSISTANT_FAILED",
                "Assistant session failed: /tmp/secret-ws claude --api-key=SECRET");

        ResponseEntity<ApiError> response = handler.handleAcpRuntime(leaky);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("ACP_ASSISTANT_FAILED", response.getBody().error().code());
        String message = response.getBody().error().message();
        assertFalse(message.contains("/tmp/secret-ws"),
                "503 body must not echo the temp workspace path");
        assertFalse(message.contains("SECRET"),
                "503 body must not echo credential text");
        assertFalse(message.contains("claude"),
                "503 body must not echo the launch command");
        assertEquals("Assistant failed to respond. Please try again.", message,
                "message must come from the ERROR_MESSAGES whitelist, never ex.getMessage()");
    }

    @Test
    void handleAcpRuntimeGenericFallbackNeverLeaksForUnknownCode() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        AcpRuntimeException leaky = new AcpRuntimeException(
                "ACP_NEVER_REGISTERED", "raw leak: /tmp/secret cmd failure");

        ResponseEntity<ApiError> response = handler.handleAcpRuntime(leaky);

        assertNotNull(response.getBody());
        assertEquals("ACP_NEVER_REGISTERED", response.getBody().error().code());
        String message = response.getBody().error().message();
        assertFalse(message.contains("/tmp/secret"));
        assertFalse(message.contains("raw leak"));
        assertFalse(message.contains("cmd failure"));
    }

    private ListAppender<ILoggingEvent> attachAppender(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }
}
