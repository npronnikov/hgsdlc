package ru.hgd.sdlc.adapters.rest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;
import ru.hgd.sdlc.application.execution.exception.RunModelException;

import java.util.List;
import java.util.Map;
import java.io.EOFException;
import java.io.IOException;
import java.net.SocketException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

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
    void disconnectedClientExceptionsDoNotProduceAnErrorBodyOrErrorLog() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ListAppender<ILoggingEvent> appender = attachAppender(GlobalExceptionHandler.class);
        try {
            for (Exception failure : List.of(
                    new IOException("Broken pipe"),
                    new SocketException("Connection reset by peer"),
                    new EOFException(),
                    new IllegalStateException("SSE write failed", new IOException("Broken pipe")),
                    new org.apache.catalina.connector.ClientAbortException("Client disconnected"))) {
                ResponseEntity<ApiError> response = handler.handleUnhandled(failure);
                assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode(), failure.toString());
                assertNull(response.getBody());
            }
            assertFalse(appender.list.stream().anyMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)));
        } finally {
            ((Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class)).detachAppender(appender);
        }
    }

    @Test
    void serverIOExceptionStillProducesAnInternalError() {
        ResponseEntity<ApiError> response = new GlobalExceptionHandler()
                .handleUnhandled(new IOException("Failed to read server artifact"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("internal_error", response.getBody().error().code());
    }

    @Test
    void brokenPipeOnAnEstablishedSseResponseDoesNotAttemptJsonConversion() throws Exception {
        StreamProbe controller = new StreamProbe();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(), new ApiResponseBodyAdvice()).build();
        var opened = mvc.perform(get("/api/test/stream")).andExpect(request().asyncStarted())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)).andReturn();
        controller.emitter.completeWithError(new IOException("Broken pipe"));
        mvc.perform(asyncDispatch(opened))
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(":connected\n\n"));
    }

    @RestController
    static class StreamProbe {
        private SseEmitter emitter;

        @GetMapping(value = "/api/test/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        public SseEmitter stream() throws IOException {
            emitter = new SseEmitter(0L);
            emitter.send(SseEmitter.event().comment("connected"));
            return emitter;
        }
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
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> violations =
                (List<Map<String, Object>>) response.getBody().error().details().get("violations");
        assertNotNull(violations, "legacy error lists get an additive validation_failed projection");
        assertEquals(2, violations.size());
        assertEquals("validation_failed", violations.get(0).get("code"));
        assertEquals("", violations.get(0).get("path"), "no invented path for legacy rules");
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
    void handleValidationProjectsViolationsAdditively() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ValidationException ex = ValidationException.ofViolations(List.of(
                ValidationViolation.body(ViolationCodes.MAX_LENGTH, "/flow_yaml/description",
                        "description must be at most 1024 characters", Map.of("max", 1024, "unit", "characters")),
                ValidationViolation.query(ViolationCodes.INVALID_FORMAT, "/cursor", "cursor has invalid format")),
                false);

        ResponseEntity<ApiError> response = handler.handleValidation(ex);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        ApiError body = response.getBody();
        assertNotNull(body);
        assertEquals("validation_error", body.error().code());
        assertEquals("description must be at most 1024 characters", body.error().message(),
                "message stays the first safe reason for legacy consumers");
        Map<String, Object> details = body.error().details();
        assertNotNull(details);
        // Legacy string list is mirrored from violations for clients that only read details.errors.
        assertEquals(List.of("description must be at most 1024 characters", "cursor has invalid format"),
                details.get("errors"));
        assertFalse(details.containsKey("violations_truncated"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> violations = (List<Map<String, Object>>) details.get("violations");
        assertNotNull(violations);
        assertEquals(2, violations.size());
        Map<String, Object> first = violations.get(0);
        assertEquals("max_length", first.get("code"));
        assertEquals("body", first.get("location"));
        assertEquals("/flow_yaml/description", first.get("path"));
        @SuppressWarnings("unchecked")
        Map<String, Object> params = (Map<String, Object>) first.get("params");
        assertEquals(1024, params.get("max"));
        assertEquals("query", violations.get(1).get("location"));
        assertEquals("/cursor", violations.get(1).get("path"));
        assertFalse(violations.get(1).containsKey("params"), "empty params are omitted");
    }

    @Test
    void handleValidationMarksTruncatedViolations() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ValidationException ex = ValidationException.ofViolations(
                List.of(ValidationViolation.body(ViolationCodes.REQUIRED, "/name", "name is required")), true);

        ResponseEntity<ApiError> response = handler.handleValidation(ex);

        Map<String, Object> details = response.getBody().error().details();
        assertEquals(true, details.get("violations_truncated"));
    }

    @Test
    void handleOptimisticLockReturnsConflictWithVersionViolation() {
        ResponseEntity<ApiError> response = new GlobalExceptionHandler().handleOptimisticLock(
                new org.springframework.dao.OptimisticLockingFailureException("stale row"));

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("conflict", response.getBody().error().code());
        List<?> violations = (List<?>) response.getBody().error().details().get("violations");
        assertEquals(1, violations.size());
        assertEquals("version_conflict", ((Map<?, ?>) violations.get(0)).get("code"));
    }

    @Test
    void handleValidationKeepsLegacyErrorsAndAddsViolations() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ValidationException ex = new ValidationException(
                "Duplicate node id: a",
                List.of("Duplicate node id: a", "Unreachable node: b"),
                List.of(ValidationViolation.body(ViolationCodes.DUPLICATE, "/flow_yaml/nodes/1/id", "Duplicate node id: a")),
                false);

        ResponseEntity<ApiError> response = handler.handleValidation(ex);

        Map<String, Object> details = response.getBody().error().details();
        assertEquals(List.of("Duplicate node id: a", "Unreachable node: b"), details.get("errors"),
                "legacy string list is untouched");
        assertNotNull(details.get("violations"));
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
