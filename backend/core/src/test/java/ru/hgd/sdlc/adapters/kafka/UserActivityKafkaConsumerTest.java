package ru.hgd.sdlc.adapters.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(OutputCaptureExtension.class)
class UserActivityKafkaConsumerTest {

    private final UserActivityEventSink store = mock(UserActivityEventSink.class);
    private final UserActivityKafkaConsumer consumer = new UserActivityKafkaConsumer(store, "reader-1");

    @Test
    void validRecordsAreHandedToTheStoreAsOneBatch() {
        UserActivityEvent first = event(UUID.randomUUID(), "alice");
        UserActivityEvent second = event(UUID.randomUUID(), "bob");

        consumer.onBatch(List.of(record(10, UserActivityEventJson.write(first)), record(11, UserActivityEventJson.write(second))));

        ArgumentCaptor<List<UserActivityEvent>> appended = ArgumentCaptor.forClass(List.class);
        verify(store).append(appended.capture());
        assertThat(appended.getValue()).containsExactly(first, second);
    }

    @Test
    void brokenForeignAndTombstoneRecordsAreSkippedWithoutStoppingTheBatch() {
        String missingField = UserActivityEventJson.write(event(UUID.randomUUID(), "mallory"))
                .replaceFirst("\"user_id\":\"mallory\",", "");
        String unknownType = UserActivityEventJson.write(event(UUID.randomUUID(), "mallory"))
                .replaceFirst("\"event_type\":\"LOGIN\"", "\"event_type\":\"SOMETHING_NEW\"");
        UserActivityEvent valid = event(UUID.randomUUID(), "alice");

        consumer.onBatch(List.of(record(10, "not json"), record(11, missingField), record(12, unknownType),
                record(13, null), record(14, UserActivityEventJson.write(valid))));

        ArgumentCaptor<List<UserActivityEvent>> appended = ArgumentCaptor.forClass(List.class);
        verify(store).append(appended.capture());
        assertThat(appended.getValue()).containsExactly(valid);
    }

    @Test
    void storeFailurePropagatesSoTheBatchIsReadAgain(CapturedOutput output) {
        doThrow(new IllegalStateException("database unavailable")).when(store).append(any());

        assertThatThrownBy(() -> consumer.onBatch(List.of(
                record(10, UserActivityEventJson.write(event(UUID.randomUUID(), "alice"))),
                record(11, UserActivityEventJson.write(event(UUID.randomUUID(), "bob"))))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("database unavailable");
        // иначе отказ базы виден только когда контейнером исчерпаны все повторы
        assertThat(output).contains("user_activity_kafka_store_write_failed events=2 first_offset=10 last_offset=11");
    }

    // запись, которую база отвергает всегда, не блокирует топик: после нескольких попыток она пропускается с отчётом о потере
    @Test
    void recordTheStoreAlwaysRejectsIsSkippedWithALossReportAfterBoundedAttempts(CapturedOutput output) {
        UserActivityEvent good = event(UUID.randomUUID(), "alice");
        UserActivityEvent poison = event(UUID.randomUUID(), "mallory");
        UserActivityEvent last = event(UUID.randomUUID(), "bob");
        doThrow(new IllegalStateException("User activity store rejected the batch: null character not permitted\nINSERT INTO ..."))
                .when(store).append(org.mockito.ArgumentMatchers.argThat(events ->
                        events.stream().anyMatch(event -> poison.id().equals(event.id()))));
        // журналом читателя служит тот же мок: отчёты о потере он принимает
        List<UserActivityEvent> reports = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            reports.addAll(invocation.getArgument(0));
            return null;
        }).when(store).append(org.mockito.ArgumentMatchers.argThat(events ->
                "audit.delivery_lost".equals(events.get(0).action())));
        List<ConsumerRecord<String, String>> records = List.of(record(10, UserActivityEventJson.write(good)),
                record(11, UserActivityEventJson.write(poison)), record(12, UserActivityEventJson.write(last)));

        // первые попытки батч не записан целиком и будет прочитан снова
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessageContaining("null character not permitted");
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessageContaining("null character not permitted");
        consumer.onBatch(records);

        // годные записи записаны, отвергнутая — пропущена, о потере говорит строка журнала читателя
        verify(store).append(List.of(good));
        verify(store).append(List.of(last));
        assertThat(reports).hasSize(1);
        UserActivityEvent report = reports.get(0);
        assertThat(report.eventType()).isEqualTo("AUDIT_DELIVERY_FAILED");
        assertThat(report.action()).isEqualTo("audit.delivery_lost");
        assertThat(report.userId()).isEqualTo("system");
        assertThat(report.result()).isEqualTo("FAILURE");
        assertThat(report.errorCode()).isEqualTo("events_lost");
        assertThat(report.sourceNode()).isEqualTo("reader-1");
        assertThat(report.details()).containsEntry("topic", "user-activity-events").containsEntry("partition", 0)
                .containsEntry("offset", 11L).containsEntry("lost_events", 1);
        // тело отвергнутой записи в отчёт не попадает, текст причины — одна строка
        assertThat(report.errorMessage()).isEqualTo("User activity store rejected the batch: null character not permitted");
        assertThat(report.details()).doesNotContainKey("mallory");
        assertThat(output).contains("user_activity_kafka_record_skipped topic=user-activity-events partition=0 offset=11");
    }

    // недоступная база — не отравленная запись: пока журнал не принимает отчёт о потере, ничего не пропускается
    @Test
    void unavailableStoreIsNeverSkipped(CapturedOutput output) {
        doThrow(new IllegalStateException("database unavailable")).when(store).append(any());
        List<ConsumerRecord<String, String>> records = List.of(
                record(10, UserActivityEventJson.write(event(UUID.randomUUID(), "alice"))));

        for (int attempt = 0; attempt < UserActivityKafkaConsumer.WHOLE_BATCH_ATTEMPTS * 3; attempt++) {
            assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("database unavailable");
        }

        assertThat(output).doesNotContain("user_activity_kafka_record_skipped");
    }

    // сбой исчерпан, но журнал так и не принял отчёт: батч будет прочитан снова, пропущенных записей нет
    @Test
    void recordIsSkippedOnlyOnceItsLossReportIsInTheJournal() {
        UserActivityEvent poison = event(UUID.randomUUID(), "mallory");
        doThrow(new IllegalStateException("rejected")).when(store).append(org.mockito.ArgumentMatchers.argThat(
                events -> events.stream().anyMatch(event -> poison.id().equals(event.id()))));
        // отчёт о потере база пока не принимает
        doThrow(new IllegalStateException("database unavailable")).when(store).append(org.mockito.ArgumentMatchers.argThat(
                events -> "audit.delivery_lost".equals(events.get(0).action())));
        List<ConsumerRecord<String, String>> records = List.of(record(10, UserActivityEventJson.write(poison)));

        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("rejected");
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("rejected");
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("rejected");
        // каждый новый проход: запись отвергнута, отчёт не принят — батч читается снова
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("rejected");

        // журнал принял отчёт: запись пропускается, и тот же батч больше не возвращается
        org.mockito.Mockito.doNothing().when(store).append(org.mockito.ArgumentMatchers.argThat(
                events -> "audit.delivery_lost".equals(events.get(0).action())));
        consumer.onBatch(records);
        // отчёт предлагался журналу на каждом проходе, начиная с третьей попытки батча
        verify(store, org.mockito.Mockito.times(3)).append(org.mockito.ArgumentMatchers.argThat(
                events -> "audit.delivery_lost".equals(events.get(0).action())));
    }

    // батч, который в конце концов записался целиком, сбрасывает счёт неудач
    @Test
    void batchThatSucceedsLaterResetsTheFailureCount() {
        UserActivityEvent first = event(UUID.randomUUID(), "alice");
        List<ConsumerRecord<String, String>> records = List.of(record(10, UserActivityEventJson.write(first)));
        doThrow(new IllegalStateException("database unavailable")).when(store).append(List.of(first));
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("database unavailable");
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("database unavailable");

        org.mockito.Mockito.doNothing().when(store).append(List.of(first));
        consumer.onBatch(records);
        // снова два сбоя подряд: батч ещё не проверяется по одной записи
        org.mockito.Mockito.doThrow(new IllegalStateException("database unavailable")).when(store).append(List.of(first));
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("database unavailable");
        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("database unavailable");
        verify(store, org.mockito.Mockito.never()).append(org.mockito.ArgumentMatchers.argThat(
                events -> "audit.delivery_lost".equals(events.get(0).action())));
    }

    @Test
    void batchWithoutUsableEventsDoesNotTouchTheStore() {
        consumer.onBatch(List.of());
        consumer.onBatch(List.of(record(10, "not json")));

        verifyNoInteractions(store);
    }

    private static ConsumerRecord<String, String> record(long offset, String value) {
        return new ConsumerRecord<>("user-activity-events", 0, offset, "key", value);
    }

    private static UserActivityEvent event(UUID id, String userId) {
        return new UserActivityEvent(null, id, Instant.parse("2026-12-07T10:15:30Z"), userId, userId, "LOGIN",
                "auth.login", "auth_session", "s-1", null, null, "SUCCESS", null, "203.0.113.42", null, "POST",
                "/api/auth/login", "req-1", 200, null, false, 1, null, null, null, null, null);
    }
}
