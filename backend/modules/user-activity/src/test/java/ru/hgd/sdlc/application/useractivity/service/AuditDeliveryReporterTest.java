package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AuditDeliveryReporterTest {

    private final UserActivityWriter writer = mock(UserActivityWriter.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final AuditDeliveryReporter reporter = new AuditDeliveryReporter(writer, recorder);
    private final Instant firstFailureAt = Instant.parse("2026-12-10T08:00:00Z");
    private final Instant recoveredAt = Instant.parse("2026-12-10T08:04:00Z");

    @Test
    void subscribeRegistersTheReporterAtTheWriter() {
        reporter.subscribe();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<UserActivityWriter.DeliveryReport>> listener =
                ArgumentCaptor.forClass(Consumer.class);
        verify(writer).addDeliveryListener(listener.capture());
        listener.getValue().accept(report(0));
        verify(recorder).record(org.mockito.ArgumentMatchers.any(UserActivityRecord.class));
    }

    @Test
    void delayedDeliveryIsReportedAsASuccessfulSystemEvent() {
        reporter.accept(report(0));

        UserActivityRecord record = captured();
        assertThat(record.getType()).isEqualTo(UserActivityType.AUDIT_DELIVERY_FAILED);
        assertThat(record.getAction()).isEqualTo("audit.delivery_recovered");
        assertThat(record.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(record.getUserId()).isEqualTo("system");
        assertThat(record.getOnBehalfOf()).isEqualTo("system");
        assertThat(record.getErrorCode()).isNull();
        assertThat(record.getDetails()).containsEntry("failed_batches", 4)
                .containsEntry("delayed_events", 100)
                .containsEntry("lost_events", 0)
                .containsEntry("first_failure_at", "2026-12-10T08:00:00Z")
                .containsEntry("recovered_at", "2026-12-10T08:04:00Z")
                .containsEntry("error", "store down");
    }

    @Test
    void lostEventsAreReportedAsAFailureWithTheStoreError() {
        reporter.accept(report(3));

        UserActivityRecord record = captured();
        assertThat(record.getAction()).isEqualTo("audit.delivery_lost");
        assertThat(record.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(record.getErrorCode()).isEqualTo("events_lost");
        assertThat(record.getErrorMessage()).isEqualTo("store down");
        assertThat(record.getDetails()).containsEntry("delayed_events", 100).containsEntry("lost_events", 3);
    }

    /** Отбракованные хранилищем события названы в отчёте о потере по идентификатору. */
    @Test
    void quarantinedEventsAreNamedInTheLossReport() {
        UUID quarantined = UUID.randomUUID();
        reporter.accept(new UserActivityWriter.DeliveryReport(firstFailureAt, recoveredAt, 4, 100, 3,
                "User activity store rejected the batch: constraint c1_no_mallory", List.of(quarantined)));

        UserActivityRecord record = captured();
        assertThat(record.getAction()).isEqualTo("audit.delivery_lost");
        assertThat(record.getErrorMessage()).contains("c1_no_mallory");
        assertThat(record.getDetails()).containsEntry("lost_events", 3)
                .containsEntry("quarantined_events", List.of(quarantined.toString()));
    }

    @Test
    void reportWithoutQuarantinedEventsNamesNone() {
        reporter.accept(report(3));

        assertThat(captured().getDetails()).doesNotContainKey("quarantined_events");
    }

    private UserActivityWriter.DeliveryReport report(int lost) {
        return new UserActivityWriter.DeliveryReport(firstFailureAt, recoveredAt, 4, 100, lost, "store down");
    }

    private UserActivityRecord captured() {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(captor.capture());
        return captor.getValue();
    }
}
