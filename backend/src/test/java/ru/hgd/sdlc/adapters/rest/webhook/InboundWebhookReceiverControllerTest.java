package ru.hgd.sdlc.adapters.rest.webhook;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import ru.hgd.sdlc.application.webhook.service.HookReceiverService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class InboundWebhookReceiverControllerTest {

    @Test
    void handleUnhandledLogsErrorWithStackTrace() {
        InboundWebhookReceiverController controller = new InboundWebhookReceiverController(mock(HookReceiverService.class));
        ListAppender<ILoggingEvent> appender = attachAppender(InboundWebhookReceiverController.class);

        ResponseEntity<InboundWebhookReceiverController.FlatInboundResponse> response =
                controller.handleUnhandled(new RuntimeException("boom"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("internal_error", response.getBody().code());
        assertTrue(appender.list.stream().anyMatch(event ->
                event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains("request_failed error_code=internal_error handler=inbound_webhook")
                        && event.getThrowableProxy() != null
        ));
    }

    private ListAppender<ILoggingEvent> attachAppender(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }
}
