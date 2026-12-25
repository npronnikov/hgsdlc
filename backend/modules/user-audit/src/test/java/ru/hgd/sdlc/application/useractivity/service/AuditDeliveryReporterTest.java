package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private final Instant oldestPendingAt = Instant.parse("2026-12-10T07:59:30Z");
    private final UUID lostId = UUID.fromString("70000000-0000-0000-0000-000000000001");

    @Test
    void subscribeRegistersTheReporterAtTheWriter() {
        reporter.subscribe();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<UserActivityWriter.DeliveryReport>> listener =
                ArgumentCaptor.forClass(Consumer.class);
        verify(writer).addDeliveryListener(listener.capture());
        listener.getValue().accept(recovered(0));
        verify(recorder).record(org.mockito.ArgumentMatchers.any(UserActivityRecord.class));
    }

    @Test
    void delayedDeliveryIsReportedAsASuccessfulSystemEvent() {
        reporter.accept(recovered(0));

        UserActivityRecord record = captured();
        assertThat(record.getType()).isEqualTo(UserActivityType.AUDIT_DELIVERY_FAILED);
        assertThat(record.getAction()).isEqualTo("audit.delivery_recovered");
        assertThat(record.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(record.getUserId()).isEqualTo("system");
        assertThat(record.getOnBehalfOf()).isEqualTo("system");
        assertThat(record.getErrorCode()).isNull();
        assertThat(record.getDetails()).containsEntry("reason", "store_recovered")
                .containsEntry("failed_batches", 4)
                .containsEntry("delayed_events", 100)
                .containsEntry("lost_events", 0)
                .containsEntry("lost_by_type", Map.of())
                .containsEntry("buffer_size", 250)
                .containsEntry("oldest_pending_at", "2026-12-10T07:59:30Z")
                .containsEntry("first_failure_at", "2026-12-10T08:00:00Z")
                .containsEntry("recovered_at", "2026-12-10T08:04:00Z");
        // текст отказа хранилища в событии нет: причина названа кодом
        assertThat(record.getErrorMessage()).isNull();
        assertThat(record.getDetails()).doesNotContainKeys("error", "last_error", "closed_at", "lost", "lost_events_unknown");
    }

    /** Потеря названа кодом: ни текста отказа хранилища, ни ключа текста в сведениях. */
    @Test
    void lostEventsAreReportedAsAFailureWithTheCodeWithoutTheStoreError() {
        reporter.accept(recovered(3));

        UserActivityRecord record = captured();
        assertThat(record.getAction()).isEqualTo("audit.delivery_lost");
        assertThat(record.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(record.getErrorCode()).isEqualTo("events_lost");
        assertThat(record.getErrorMessage()).isNull();
        assertThat(record.getDetails()).containsEntry("delayed_events", 100).containsEntry("lost_events", 3)
                .containsEntry("lost_by_type", Map.of("USER_MUTATION", 3))
                .doesNotContainKeys("last_error", "error");
    }

    /** Потерянные события названы поимённо: по идентичности строка реестра журнала приложения находится и после падения процесса. */
    @Test
    void lossReportNamesEveryLostEventItKnows() {
        reporter.accept(shutdown(2, "store down"));

        UserActivityRecord record = captured();
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("id", lostId.toString());
        identity.put("type", "USER_MUTATION");
        identity.put("action", "runs.create");
        identity.put("user_id", "alice");
        identity.put("entity_type", "run");
        identity.put("entity_id", "11111111-2222-3333-4444-555555555555");
        identity.put("occurred_at", "2026-12-10T07:59:31Z");
        assertThat(record.getDetails()).containsEntry("lost", List.of(identity));
        assertThat(record.getDetails()).containsEntry("lost_by_type", Map.of("USER_MUTATION", 2));
        // серия закрыта остановкой, а не возвращением хранилища: время закрытия не называется восстановлением
        assertThat(record.getDetails()).containsEntry("reason", "shutdown")
                .containsEntry("closed_at", "2026-12-10T08:04:00Z")
                .doesNotContainKey("recovered_at");
    }

    /** Отбракованные хранилищем события названы в отчёте о потере по идентификатору. */
    @Test
    void quarantinedEventsAreNamedInTheLossReport() {
        UUID quarantined = UUID.randomUUID();
        UserActivityWriter.DeliveryReport report = new UserActivityWriter.DeliveryReport(
                UserActivityWriter.REASON_RECOVERED, firstFailureAt, recoveredAt, 4, 100, 3, false,
                "User activity store rejected the batch: constraint c1_no_mallory", 250, oldestPendingAt,
                Map.of("USER_MUTATION", 3), List.of(), List.of(quarantined), null, null, 0);
        reporter.accept(report);

        UserActivityRecord record = captured();
        assertThat(record.getAction()).isEqualTo("audit.delivery_lost");
        assertThat(record.getErrorMessage()).isNull();
        assertThat(record.getDetails()).containsEntry("lost_events", 3)
                .containsEntry("quarantined_events", List.of(quarantined.toString()))
                .doesNotContainKey("lost");
    }

    @Test
    void reportWithoutQuarantinedEventsNamesNone() {
        reporter.accept(recovered(3));

        assertThat(captured().getDetails()).doesNotContainKey("quarantined_events");
    }

    /** Текст отказа хранилища — с оператором SQL и путём адреса — в событии нет ни в колонке, ни в сведениях. */
    @Test
    void storeErrorIsNotWrittenToTheEvent() {
        String storeError = "PreparedStatementCallback; bad SQL grammar [select seq, details_json from "
                + "audit.user_activity_events where seq > ?]; jdbc:postgresql://db:5432/audit?user=journal; "
                + "nested exception is psql";
        reporter.accept(shutdown(1, storeError));

        UserActivityRecord record = captured();
        assertThat(record.getErrorMessage()).isNull();
        assertThat(record.getDetails()).doesNotContainKey("last_error");
        assertThat(String.valueOf(record.getDetails())).doesNotContain("details_json").doesNotContain("/audit?user");
    }

    /** Прошлый запуск не остановился: потеря есть, её размер неизвестен — известно лишь, сколько ждало по метке. */
    @Test
    void uncleanShutdownIsReportedAsALossOfUnknownSize() {
        Instant previousStartedAt = firstFailureAt.minusSeconds(3_600);
        reporter.accept(new UserActivityWriter.DeliveryReport(UserActivityWriter.REASON_UNCLEAN_SHUTDOWN, firstFailureAt,
                recoveredAt, 0, 0, 0, true, null, 7, firstFailureAt, Map.of(), List.of(), List.of(),
                previousStartedAt, firstFailureAt.minusSeconds(5), 7));

        UserActivityRecord record = captured();
        assertThat(record.getAction()).isEqualTo("audit.delivery_lost");
        assertThat(record.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(record.getErrorCode()).isEqualTo("unclean_shutdown");
        assertThat(record.getErrorMessage()).isNull();
        assertThat(record.getDetails())
                .containsEntry("reason", "unclean_shutdown")
                .containsEntry("lost_events", 0)
                .containsEntry("lost_events_unknown", true)
                .containsEntry("last_known_pending", 7)
                .containsEntry("buffer_size", 7)
                .containsEntry("previous_started_at", previousStartedAt.toString())
                .containsEntry("previous_marker_at", firstFailureAt.minusSeconds(5).toString())
                .containsEntry("first_failure_at", firstFailureAt.toString())
                .containsEntry("closed_at", recoveredAt.toString())
                .doesNotContainKeys("last_error", "recovered_at");
    }

    private UserActivityWriter.DeliveryReport recovered(int lost) {
        return new UserActivityWriter.DeliveryReport(UserActivityWriter.REASON_RECOVERED, firstFailureAt, recoveredAt, 4,
                100, lost, false, "store down", 250, oldestPendingAt,
                lost == 0 ? Map.of() : Map.of("USER_MUTATION", lost), lost == 0 ? List.of() : List.of(lostEvent()),
                List.of(), null, null, 0);
    }

    private UserActivityWriter.DeliveryReport shutdown(int lost, String lastError) {
        return new UserActivityWriter.DeliveryReport(UserActivityWriter.REASON_SHUTDOWN, firstFailureAt, recoveredAt, 4,
                100, lost, false, lastError, 250, oldestPendingAt, Map.of("USER_MUTATION", lost),
                List.of(lostEvent()), List.of(), null, null, 0);
    }

    private UserActivityWriter.LostEvent lostEvent() {
        return new UserActivityWriter.LostEvent(lostId, "USER_MUTATION", "runs.create", "alice", "run",
                "11111111-2222-3333-4444-555555555555", oldestPendingAt.plusSeconds(1));
    }

    private UserActivityRecord captured() {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(captor.capture());
        return captor.getValue();
    }
}
