package ru.hgd.sdlc.runtime.support;

import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/** Stable fake queue receipts preserve the tests' distinction between enqueue and after-commit delivery. */
public final class NotificationTestDeliveries {
    private NotificationTestDeliveries() {}

    public static void stubEnqueue(HookDispatchService service) {
        when(service.enqueue(any(UUID.class), any(WebhookEvent.class)))
                .thenAnswer(call -> ids(call.getArgument(0), call.getArgument(1)));
    }

    public static List<UUID> ids(UUID run, WebhookEvent event) {
        return List.of(run, eventId(event));
    }

    public static WebhookEvent event(List<UUID> ids) {
        return java.util.Arrays.stream(WebhookEvent.values()).filter(event -> eventId(event).equals(ids.getLast()))
                .findFirst().orElseThrow();
    }

    private static UUID eventId(WebhookEvent event) {
        return UUID.nameUUIDFromBytes(event.name().getBytes(StandardCharsets.UTF_8));
    }
}
