package ru.hgd.sdlc.application.webhook.port.out;

import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface NotificationOutboxPort {
    UUID enqueue(UUID runId, UUID hookId, WebhookEvent event, String payload);
    List<UUID> due(int limit);
    Optional<Claim> claim(UUID id, boolean immediate);
    Optional<Destination> currentDestination(UUID hookId);
    boolean pause(Claim claim, PauseReason reason);
    Map<UUID, Long> pausedCounts(UUID projectId);
    long pausedCount(UUID hookId);
    int resume(UUID hookId);
    boolean retry(Claim claim, Duration delay);
    boolean complete(Claim claim, Integer httpStatus, String error);

    enum PauseReason { SECRET_UNAVAILABLE }

    record Claim(UUID id, UUID runId, UUID hookId, WebhookEvent event, String payload, int attempt,
                 UUID token, Destination destination) {}
    record Destination(String url, String method, String headerName, String secretRef) {
        @Override public String toString() { return "Notification destination"; }
    }
}
