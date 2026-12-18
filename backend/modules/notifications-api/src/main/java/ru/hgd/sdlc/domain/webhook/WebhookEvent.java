package ru.hgd.sdlc.domain.webhook;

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
    AWAITING_MERGE,
    EXTERNAL_GATE_WAITING,
    EXTERNAL_GATE_RESOLVED;

    public static Optional<WebhookEvent> fromAuditEvent(String eventType) {
        if (eventType == null || eventType.isBlank()) {
            return Optional.empty();
        }
        return switch (eventType) {
            case "run_started" -> Optional.of(RUN_STARTED);
            case "run_completed" -> Optional.of(RUN_COMPLETED);
            case "run_failed" -> Optional.of(RUN_FAILED);
            case "run_crashed" -> Optional.of(RUN_CRASHED);
            case "run_cancelled" -> Optional.of(RUN_CANCELLED);
            case "gate_opened" -> Optional.of(GATE_WAITING);
            // Внешний гейт: припаркован на ожидании внешней системы и терминально
            // разрешён (успех/rework/timeout — с маршрутом в payload аудита)
            case "external_gate_opened" -> Optional.of(EXTERNAL_GATE_WAITING);
            case "external_gate_resolved", "external_gate_timed_out" -> Optional.of(EXTERNAL_GATE_RESOLVED);
            case "gate_approved", "gate_input_submitted",
                    "gate_rework_requested" -> Optional.of(GATE_DECIDED);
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
