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
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlobalExceptionHandlerTest {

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
    void handleAcpProcessLimitReachedReturnsConflictWithDetails() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleAcpProcessLimitReached(
                new AcpProcessLimitReachedException(
                        "ACP process limit reached",
                        Map.of("max_live_processes", 1, "live_processes", 1)
                )
        );

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("ACP_PROCESS_LIMIT_REACHED", response.getBody().error().code());
        assertEquals("ACP process limit reached", response.getBody().error().message());
        assertEquals(1, response.getBody().error().details().get("max_live_processes"));
    }

    @Test
    void handleCapacityUnavailableReturnsServiceUnavailableWithDetails() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiError> response = handler.handleCapacityUnavailable(
                new CapacityUnavailableException(
                        "ACP process limit reached",
                        Map.of("max_live_processes", 1, "live_processes", 1)
                )
        );

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("ACP_CAPACITY_UNAVAILABLE", response.getBody().error().code());
        assertEquals("ACP process limit reached", response.getBody().error().message());
        assertEquals(1, response.getBody().error().details().get("max_live_processes"));
    }

    private ListAppender<ILoggingEvent> attachAppender(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }
}
