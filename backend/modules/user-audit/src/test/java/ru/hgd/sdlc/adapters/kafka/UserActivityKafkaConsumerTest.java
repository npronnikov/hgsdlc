package ru.hgd.sdlc.adapters.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityQuarantinePort;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// Исключения нет — значит контейнер подтверждает смещение батча: отвергнутая запись не перепоставляется.
@ExtendWith(OutputCaptureExtension.class)
class UserActivityKafkaConsumerTest {

    private final UserActivityEventSink store = mock(UserActivityEventSink.class);
    private final UserActivityQuarantinePort quarantine = mock(UserActivityQuarantinePort.class);
    private final UserActivityKafkaConsumer consumer =
            new UserActivityKafkaConsumer(store, quarantine, new DefaultActivityDetailsSanitizer(new ObjectMapper()), "reader-1");

    @Test
    void recordOfUnsupportedSchemaVersionIsQuarantinedAndTheOffsetAdvances() {
        String valid = event(UUID.randomUUID(), "alice");
        List<ConsumerRecord<String, String>> records = List.of(
                versioned(10, 9, valid), versioned(11, null, valid), versioned(12, "not-a-number", valid),
                record(13, valid));

        assertThatCode(() -> consumer.onBatch(records)).doesNotThrowAnyException();

        assertThat(quarantined()).extracting(UserActivityQuarantinePort.Rejected::reason).containsExactly(
                "schema_version_unsupported", "schema_version_missing", "schema_version_unsupported");
        // годные записи батча после отвергнутых записаны — партиция не остановилась
        verify(store).append(List.of(UserActivityEventJson.read(valid)));
    }

    @Test
    void unknownTypeOrResultNeverReachesTheTable() {
        List<ConsumerRecord<String, String>> records = List.of(
                record(10, with("event_type", "SOMETHING_NEW")),
                record(11, with("result", "MAYBE")),
                record(12, event(UUID.randomUUID(), "alice").replaceFirst("\"action\":\"project.marker\",", "")),
                record(13, "not json"),
                record(14, null));

        assertThatCode(() -> consumer.onBatch(records)).doesNotThrowAnyException();

        assertThat(quarantined()).extracting(UserActivityQuarantinePort.Rejected::reason).containsExactly(
                "user_activity_event_unknown_value", "user_activity_event_unknown_value",
                "user_activity_event_missing_field", "user_activity_event_malformed", "user_activity_event_empty");
        // тело сохранено как есть: по нему видно, что именно не принято
        assertThat(quarantined().get(2).payload()).contains("\"user_id\":\"alice\"").doesNotContain("\"action\"");
        verifyNoInteractions(store);
    }

    @Test
    void validRecordIsInsertedSanitised() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("password", "hunter2-secret-value");
        details.put("attempt", 3);
        UserActivityEvent foreign = new UserActivityEvent(null, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:30Z"),
                "u".repeat(300), null, "LOGIN", "auth.login", "auth_session", "s-1", "Token abcdefgh12345678", null,
                "SUCCESS", null, "203.0.113.42", "Mozilla/5.0", "POST", "/api/tokens?token=abcdefgh12345678", "req-1", 200,
                null, false, 0, details, null, null, "node-9", "password= hunter2-secret-value rejected");

        consumer.onBatch(List.of(record(10, UserActivityEventJson.write(foreign))));

        ArgumentCaptor<List<UserActivityEvent>> appended = ArgumentCaptor.forClass(List.class);
        verify(store).append(appended.capture());
        assertThat(appended.getValue()).hasSize(1);
        UserActivityEvent stored = appended.getValue().get(0);
        // тот же путь, что у захвата по HTTP: усечение по колонке, маскировка секретов, границы события
        assertThat(stored.userId()).hasSize(128);
        assertThat(stored.usernameSnapshot()).isEqualTo(stored.userId());
        assertThat(stored.httpPath()).isEqualTo("/api/tokens?[redacted]");
        assertThat(stored.entityTitle()).isEqualTo("Token [redacted]");
        // IP хранится полностью — как и у захвата по HTTP
        assertThat(stored.ip()).isEqualTo("203.0.113.42");
        assertThat(stored.coalesceCount()).isEqualTo(1);
        assertThat(stored.details()).containsEntry("password", "[redacted]").containsEntry("attempt", 3);
        assertThat(stored.id()).isEqualTo(foreign.id());
        assertThat(stored.occurredAt()).isEqualTo(foreign.occurredAt());
        assertThat(stored.eventType()).isEqualTo("LOGIN");
        assertThat(stored.sourceNode()).isEqualTo("node-9");
        verifyNoInteractions(quarantine);
    }

    @Test
    void unexpectedParseFailureIsQuarantinedNotRedelivered() {
        // сбой там, где его не ждут: маскировка упала не-контрактным исключением
        ActivityDetailsSanitizer exploding = mock(ActivityDetailsSanitizer.class);
        when(exploding.sanitizeValue(any())).thenThrow(new NullPointerException("boom hunter2-secret-value"));
        UserActivityKafkaConsumer reader = new UserActivityKafkaConsumer(store, quarantine, exploding, "reader-1");

        assertThatCode(() -> reader.onBatch(List.of(record(10, event(UUID.randomUUID(), "mallory")))))
                .doesNotThrowAnyException();

        // код причины — имя исключения, а не его текст: в тексте может быть значение записи
        assertThat(quarantined()).singleElement().satisfies(rejected -> {
            assertThat(rejected.reason()).isEqualTo("NullPointerException");
            assertThat(rejected.offset()).isEqualTo(10L);
            assertThat(rejected.partition()).isZero();
            assertThat(rejected.topic()).isEqualTo("user-activity-events");
            assertThat(rejected.payload()).contains("mallory");
        });
        verifyNoInteractions(store);
    }

    @Test
    void unavailableQuarantinePropagatesSoTheBatchIsReadAgain() {
        doThrow(new IllegalStateException("database unavailable")).when(quarantine).quarantine(any());

        // карантин не записан — смещение не подтверждается, иначе отвергнутая запись потеряна
        assertThatThrownBy(() -> consumer.onBatch(List.of(versioned(10, 9, "not json"))))
                .hasMessage("database unavailable");
    }

    @Test
    void storeFailurePropagatesSoTheBatchIsReadAgain(CapturedOutput output) {
        doThrow(new IllegalStateException("database unavailable")).when(store).append(any());

        assertThatThrownBy(() -> consumer.onBatch(List.of(
                record(10, event(UUID.randomUUID(), "alice")),
                record(11, event(UUID.randomUUID(), "bob")))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("database unavailable");
        // иначе отказ базы виден только когда контейнером исчерпаны все повторы
        assertThat(output).contains("user_activity_kafka_store_write_failed events=2 first_offset=10 last_offset=11");
        verifyNoInteractions(quarantine);
    }

    // запись, которую база отвергает всегда, не блокирует топик: после нескольких попыток она пропускается с отчётом о потере
    @Test
    void recordTheStoreAlwaysRejectsIsSkippedWithALossReportAfterBoundedAttempts(CapturedOutput output) {
        UserActivityEvent good = contract(UUID.randomUUID(), "alice");
        UserActivityEvent poison = contract(UUID.randomUUID(), "mallory");
        UserActivityEvent last = contract(UUID.randomUUID(), "bob");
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
        verifyNoInteractions(quarantine);
    }

    // недоступная база — не отравленная запись: пока журнал не принимает отчёт о потере, ничего не пропускается
    @Test
    void unavailableStoreIsNeverSkipped(CapturedOutput output) {
        doThrow(new IllegalStateException("database unavailable")).when(store).append(any());
        List<ConsumerRecord<String, String>> records = List.of(
                record(10, event(UUID.randomUUID(), "alice")));

        for (int attempt = 0; attempt < AuditJournalDefaults.Kafka.WHOLE_BATCH_ATTEMPTS * 3; attempt++) {
            assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("database unavailable");
        }

        assertThat(output).doesNotContain("user_activity_kafka_record_skipped");
    }

    // сбой исчерпан, но журнал так и не принял отчёт: батч будет прочитан снова, пропущенных записей нет
    @Test
    void recordIsSkippedOnlyOnceItsLossReportIsInTheJournal() {
        UserActivityEvent poison = contract(UUID.randomUUID(), "mallory");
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
        UserActivityEvent first = contract(UUID.randomUUID(), "alice");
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
        verify(store, never()).append(org.mockito.ArgumentMatchers.argThat(
                events -> "audit.delivery_lost".equals(events.get(0).action())));
    }

    @Test
    void batchWithoutUsableEventsDoesNotTouchTheStore() {
        consumer.onBatch(List.of());
        consumer.onBatch(List.of(record(10, "not json")));

        verifyNoInteractions(store);
        assertThat(quarantined()).hasSize(1);
    }

    private List<UserActivityQuarantinePort.Rejected> quarantined() {
        ArgumentCaptor<UserActivityQuarantinePort.Rejected> captured = ArgumentCaptor.forClass(UserActivityQuarantinePort.Rejected.class);
        verify(quarantine, org.mockito.Mockito.atLeastOnce()).quarantine(captured.capture());
        return captured.getAllValues();
    }

    /** Запись с заголовком версии схемы, каким её кладёт в топик адаптер записи. */
    private static ConsumerRecord<String, String> record(long offset, String value) {
        return versioned(offset, UserActivityEvent.SCHEMA_VERSION, value);
    }

    /** Заголовок версии: число — как его ставит адаптер записи, иное — чужая запись, null — без заголовка. */
    private static ConsumerRecord<String, String> versioned(long offset, Object version, String value) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("user-activity-events", 0, offset, "key", value);
        if (version != null) {
            record.headers().add(KafkaUserActivitySink.SCHEMA_VERSION_HEADER,
                    version.toString().getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    private static String with(String field, String value) {
        return event(UUID.randomUUID(), "alice").replaceFirst("\"" + field + "\":\"[A-Z_]+\"", "\"" + field + "\":\"" + value + "\"");
    }

    private static String event(UUID id, String userId) {
        return UserActivityEventJson.write(contract(id, userId));
    }

    private static UserActivityEvent contract(UUID id, String userId) {
        // событие вне группы входа: фабрика меняет у таких только границы и маскировку, поэтому оно равно себе
        return new UserActivityEvent(null, id, Instant.parse("2026-12-07T10:15:30Z"), userId, userId,
                "USER_MUTATION", "project.marker", "project", "p-1", null, null, "SUCCESS", null, "203.0.113.42", null, "POST",
                "/api/projects/p-1", "req-1", 200, null, false, 1, null, null, null, null, null);
    }
}
