package ru.hgd.sdlc.domain.webhook;

import ru.hgd.sdlc.domain.execution.AuditEvent;

import java.util.Locale;
import java.util.Optional;

public enum WebhookEvent {
    RUN_STARTED,
    RUN_COMPLETED,
    RUN_FAILED,
    RUN_CRASHED,
    RUN_CANCELLED,
    GATE_WAITING,
    GATE_DECIDED,
    WAITING_PUBLISH,
    PUBLISH_STARTED,
    PUBLISH_COMPLETED,
    PUBLISH_FAILED,
    AWAITING_MERGE;

    public static Optional<WebhookEvent> fromAuditEvent(String eventType) {
        if (eventType == null || eventType.isBlank()) {
            return Optional.empty();
        }
        return switch (eventType) {
            case AuditEvent.RUN_STARTED -> Optional.of(RUN_STARTED);
            case AuditEvent.RUN_COMPLETED -> Optional.of(RUN_COMPLETED);
            case AuditEvent.RUN_FAILED -> Optional.of(RUN_FAILED);
            case AuditEvent.RUN_CRASHED -> Optional.of(RUN_CRASHED);
            case AuditEvent.RUN_CANCELLED -> Optional.of(RUN_CANCELLED);
            case "gate_opened" -> Optional.of(GATE_WAITING);
            case AuditEvent.GATE_APPROVED, AuditEvent.GATE_INPUT_SUBMITTED,
                    AuditEvent.GATE_REWORK_REQUESTED -> Optional.of(GATE_DECIDED);
            case "run_waiting_publish" -> Optional.of(WAITING_PUBLISH);
            // PR-группа открыта, ран ждёт ручного мёрджа в SCM-хосте
            case "publish_awaiting_pr_merge" -> Optional.of(AWAITING_MERGE);
            case "publish_started" -> Optional.of(PUBLISH_STARTED);
            case "publish_failed" -> Optional.of(PUBLISH_FAILED);
            default -> {
                String normalized = eventType.trim().toUpperCase(Locale.ROOT);
                try {
                    yield Optional.of(WebhookEvent.valueOf(normalized));
                } catch (IllegalArgumentException ex) {
                    yield Optional.empty();
                }
            }
        };
    }
}
