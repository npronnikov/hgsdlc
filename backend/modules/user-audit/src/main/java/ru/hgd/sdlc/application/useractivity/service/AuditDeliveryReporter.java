package ru.hgd.sdlc.application.useractivity.service;

import lombok.RequiredArgsConstructor;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Итог сбоя доставки — событие журнала. Пока хранилище недоступно, писать некуда; когда оно
 * приняло всё накопленное, в журнал попадает отчёт: сколько записей не было принято с первого
 * раза, сколько дошло с задержкой и сколько потеряно — по типам и поимённо. Потеря — отдельное
 * действие с неуспешным результатом: она видна в ленте и в выгрузке.
 * <p>
 * Тот же путь у итогов, которые писатель узнаёт на старте: прошлый запуск не остановился
 * корректно (размер потери неизвестен) либо остановился, не сумев записать итог в недоступное
 * хранилище (итог сохранён в метке состояния).
 */
@Service
@RequiredArgsConstructor
public class AuditDeliveryReporter implements Consumer<UserActivityWriter.DeliveryReport> {

    static final String ACTION_RECOVERED = "audit.delivery_recovered";
    static final String ACTION_LOST = "audit.delivery_lost";
    static final String CODE_LOST = "events_lost";
    static final String CODE_UNCLEAN_SHUTDOWN = "unclean_shutdown";
    private static final String SYSTEM_ACTOR = "system";

    private final UserActivityWriter writer;
    private final UserActivityRecorder recorder;

    @PostConstruct
    void subscribe() {
        writer.addDeliveryListener(this);
    }

    @Override
    public void accept(UserActivityWriter.DeliveryReport report) {
        boolean unclean = UserActivityWriter.REASON_UNCLEAN_SHUTDOWN.equals(report.reason());
        boolean lostSomething = unclean || report.lostEvents() > 0;
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", report.reason());
        details.put("failed_batches", report.failedBatches());
        details.put("delayed_events", report.delayedEvents());
        details.put("lost_events", report.lostEvents());
        details.put("lost_by_type", report.lostByType());
        details.put("buffer_size", report.bufferSize());
        if (report.oldestPendingAt() != null) {
            details.put("oldest_pending_at", report.oldestPendingAt().toString());
        }
        if (report.firstFailureAt() != null) {
            details.put("first_failure_at", report.firstFailureAt().toString());
        }
        // восстановившимся сериям — время возвращения хранилища, остальным — время закрытия
        details.put(UserActivityWriter.REASON_RECOVERED.equals(report.reason()) ? "recovered_at" : "closed_at",
                report.closedAt().toString());
        // текст отказа хранилища в событии не хранится: причина названа кодом, текст остаётся в журнале приложения
        if (!report.quarantinedEvents().isEmpty()) {
            // события, которые хранилище отвергло по содержимому: названы поимённо, сохранены в карантине
            details.put("quarantined_events", report.quarantinedEvents().stream().map(UUID::toString).toList());
        }
        if (!report.lost().isEmpty()) {
            // потерянные события поимённо: по ним строка реестра журнала приложения находится и после падения процесса
            details.put("lost", report.lost().stream().map(AuditDeliveryReporter::identity).toList());
        }
        if (unclean) {
            // сколько ждало хранилища, знает только метка прошлого запуска; остальное не известно никому
            details.put("lost_events_unknown", true);
            details.put("last_known_pending", report.lastKnownPending());
            if (report.previousStartedAt() != null) {
                details.put("previous_started_at", report.previousStartedAt().toString());
            }
            if (report.previousMarkerAt() != null) {
                details.put("previous_marker_at", report.previousMarkerAt().toString());
            }
        }
        recorder.record(UserActivityRecord.builder()
                // идентификатор из содержания итога: повтор после падения не удваивает строку журнала
                .id(report.eventId())
                .type(UserActivityType.AUDIT_DELIVERY_FAILED)
                .action(lostSomething ? ACTION_LOST : ACTION_RECOVERED)
                .userId(SYSTEM_ACTOR)
                .displayName(SYSTEM_ACTOR)
                .onBehalfOf(SYSTEM_ACTOR)
                .entityType("user_activity")
                .result(lostSomething ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .errorCode(unclean ? CODE_UNCLEAN_SHUTDOWN : lostSomething ? CODE_LOST : null)
                .details(details)
                .build());
    }

    private static Map<String, Object> identity(UserActivityWriter.LostEvent lost) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("id", lost.id().toString());
        put(identity, "type", lost.type());
        put(identity, "action", lost.action());
        put(identity, "user_id", lost.userId());
        put(identity, "entity_type", lost.entityType());
        put(identity, "entity_id", lost.entityId());
        if (lost.occurredAt() != null) {
            identity.put("occurred_at", lost.occurredAt().toString());
        }
        return identity;
    }

    private static void put(Map<String, Object> target, String key, String value) {
        if (value != null) {
            target.put(key, value);
        }
    }
}
