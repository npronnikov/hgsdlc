package ru.hgd.sdlc.application.useractivity.service;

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
 * раза, сколько дошло с задержкой и сколько потеряно. Потеря — отдельное действие с неуспешным
 * результатом: она видна в ленте и в выгрузке.
 */
@Service
public class AuditDeliveryReporter implements Consumer<UserActivityWriter.DeliveryReport> {

    private final UserActivityWriter writer;
    private final UserActivityRecorder recorder;

    public AuditDeliveryReporter(UserActivityWriter writer, UserActivityRecorder recorder) {
        this.writer = writer;
        this.recorder = recorder;
    }

    @PostConstruct
    void subscribe() {
        writer.addDeliveryListener(this);
    }

    @Override
    public void accept(UserActivityWriter.DeliveryReport report) {
        boolean lostSomething = report.lostEvents() > 0;
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("failed_batches", report.failedBatches());
        details.put("delayed_events", report.delayedEvents());
        details.put("lost_events", report.lostEvents());
        details.put("first_failure_at", report.firstFailureAt().toString());
        details.put("recovered_at", report.recoveredAt().toString());
        details.put("error", report.lastError());
        if (!report.quarantinedEvents().isEmpty()) {
            // события, которые хранилище отвергло по содержимому: названы поимённо, сохранены в карантине
            details.put("quarantined_events", report.quarantinedEvents().stream().map(UUID::toString).toList());
        }
        recorder.record(UserActivityRecord.builder()
                .type(UserActivityType.AUDIT_DELIVERY_FAILED)
                .action(lostSomething ? "audit.delivery_lost" : "audit.delivery_recovered")
                .userId("system")
                .displayName("system")
                .onBehalfOf("system")
                .entityType("user_activity")
                .result(lostSomething ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .errorCode(lostSomething ? "events_lost" : null)
                .errorMessage(lostSomething ? report.lastError() : null)
                .details(details)
                .build());
    }
}
