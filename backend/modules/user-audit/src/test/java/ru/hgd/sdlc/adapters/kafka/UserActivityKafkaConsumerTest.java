package ru.hgd.sdlc.adapters.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink.RejectedBatchException;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityQuarantinePort;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

// Исключения нет — значит контейнер подтверждает смещение батча: отвергнутая запись не перепоставляется.
@ExtendWith(OutputCaptureExtension.class)
class UserActivityKafkaConsumerTest {

    private final UserActivityEventSink store = mock(UserActivityEventSink.class);
    private final UserActivityQuarantinePort quarantine = mock(UserActivityQuarantinePort.class);
    private final UserActivityKafkaConsumer consumer =
            new UserActivityKafkaConsumer(store, quarantine, new DefaultActivityDetailsSanitizer(new ObjectMapper()));

    @Test
    void recordOfUnsupportedSchemaVersionIsQuarantinedAndTheOffsetAdvances() {
        String valid = event(UUID.randomUUID(), "alice");
        List<ConsumerRecord<String, byte[]>> records = List.of(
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
        List<ConsumerRecord<String, byte[]>> records = List.of(
                record(10, with("event_type", "SOMETHING_NEW")),
                record(11, with("result", "MAYBE")),
                record(12, event(UUID.randomUUID(), "alice").replaceFirst("\"action\":\"project.marker\",", "")),
                record(13, "not json"),
                record(14, (String) null));

        assertThatCode(() -> consumer.onBatch(records)).doesNotThrowAnyException();

        assertThat(quarantined()).extracting(UserActivityQuarantinePort.Rejected::reason).containsExactly(
                "user_activity_event_unknown_value", "user_activity_event_unknown_value",
                "user_activity_event_missing_field", "user_activity_event_malformed", "user_activity_event_empty");
        // тело сохранено как есть: по нему видно, что именно не принято
        assertThat(body(quarantined().get(2))).contains("\"user_id\":\"alice\"").doesNotContain("\"action\"");
        assertThat(quarantined().get(4).payload()).isEmpty();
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
        UserActivityKafkaConsumer reader = new UserActivityKafkaConsumer(store, quarantine, exploding);

        assertThatCode(() -> reader.onBatch(List.of(record(10, event(UUID.randomUUID(), "mallory")))))
                .doesNotThrowAnyException();

        // код причины — имя исключения, а не его текст: в тексте может быть значение записи
        assertThat(quarantined()).singleElement().satisfies(rejected -> {
            assertThat(rejected.reason()).isEqualTo("NullPointerException");
            assertThat(rejected.offset()).isEqualTo(10L);
            assertThat(rejected.partition()).isZero();
            assertThat(rejected.topic()).isEqualTo("user-activity-events");
            assertThat(body(rejected)).contains("mallory");
        });
        verifyNoInteractions(store);
    }

    // код причины не длиннее столбца: более длинный база отвергла бы, и карантин не записан
    @Test
    void quarantineReasonIsCutToTheColumnWidth() {
        ActivityDetailsSanitizer exploding = mock(ActivityDetailsSanitizer.class);
        when(exploding.sanitizeValue(any())).thenThrow(new IllegalArgumentException("x".repeat(80)));
        UserActivityKafkaConsumer reader = new UserActivityKafkaConsumer(store, quarantine, exploding);

        reader.onBatch(List.of(record(10, event(UUID.randomUUID(), "mallory"))));

        assertThat(quarantined()).singleElement()
                .satisfies(rejected -> assertThat(rejected.reason()).hasSize(64).isEqualTo("x".repeat(64)));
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

    // база недоступна: каждая доставка батча — исключение контейнеру, сколько бы их ни было. Запись не
    // пишется по одной и не пропускается, даже если база принимает другие записи: вывод о потере по одним
    // отказам записи терял корректное событие, как только база возвращалась к следующему обращению
    @Test
    void unavailableStoreIsNeverGivenUpOn(CapturedOutput output) {
        UserActivityEvent first = contract(UUID.randomUUID(), "alice");
        UserActivityEvent second = contract(UUID.randomUUID(), "bob");
        List<UserActivityEvent> batch = List.of(first, second);
        doThrow(new IllegalStateException("database unavailable")).when(store).append(batch);

        // десятая по счёту доставка всё ещё читается заново
        for (int delivery = 0; delivery < 10; delivery++) {
            assertThatThrownBy(() -> consumer.onBatch(List.of(
                    record(10, UserActivityEventJson.write(first)), record(11, UserActivityEventJson.write(second)))))
                    .hasMessage("database unavailable");
        }

        // одна попытка на доставку — самим батчем: без ручных повторов и без записи по одной
        verify(store, org.mockito.Mockito.times(10)).append(batch);
        verifyNoMoreInteractions(store);
        assertThat(output).doesNotContain("user_activity_kafka_record_quarantined");
        verifyNoInteractions(quarantine);
    }

    // база вернулась сразу после неудачной попытки: следующая доставка записывает события ровно один раз
    @Test
    void storeRecoveredAfterAFailedAttemptDeliversTheEventsExactlyOnce() {
        UserActivityEvent first = contract(UUID.randomUUID(), "alice");
        UserActivityEvent second = contract(UUID.randomUUID(), "bob");
        List<UserActivityEvent> batch = List.of(first, second);
        doThrow(new IllegalStateException("database unavailable")).when(store).append(batch);
        List<ConsumerRecord<String, byte[]>> records = List.of(
                record(10, UserActivityEventJson.write(first)), record(11, UserActivityEventJson.write(second)));

        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("database unavailable");
        org.mockito.Mockito.doNothing().when(store).append(batch);
        assertThatCode(() -> consumer.onBatch(records)).doesNotThrowAnyException();

        verify(store, org.mockito.Mockito.times(2)).append(batch);
        verifyNoMoreInteractions(store);
        verifyNoInteractions(quarantine);
    }

    // база отвергла батч по содержимому: записи пишутся по одной, отвергнутая уходит в карантин — целиком,
    // с телом и кодом причины, — а соседние записываются
    @Test
    void contentRejectedRecordIsQuarantinedAndTheRestIsWritten(CapturedOutput output) {
        UserActivityEvent good = contract(UUID.randomUUID(), "alice");
        UserActivityEvent poison = contract(UUID.randomUUID(), "mallory");
        UserActivityEvent last = contract(UUID.randomUUID(), "bob");
        doThrow(new RejectedBatchException("User activity store rejected the batch: value too long\nINSERT INTO ...",
                new SQLException("value too long for type character varying(64)", "22001")))
                .when(store).append(org.mockito.ArgumentMatchers.argThat(events ->
                        events.size() > 1 || events.get(0).equals(poison)));
        List<ConsumerRecord<String, byte[]>> records = List.of(
                record(10, UserActivityEventJson.write(good)), record(11, UserActivityEventJson.write(poison)),
                record(12, UserActivityEventJson.write(last)));

        assertThatCode(() -> consumer.onBatch(records)).doesNotThrowAnyException();

        verify(store, org.mockito.Mockito.times(1)).append(List.of(good, poison, last));
        verify(store).append(List.of(good));
        verify(store).append(List.of(poison));
        verify(store).append(List.of(last));
        verifyNoMoreInteractions(store);
        assertThat(quarantined()).singleElement().satisfies(rejected -> {
            assertThat(rejected.offset()).isEqualTo(11L);
            // код причины — класс исключения и состояние SQL, без текста базы: в нём бывает значение записи
            assertThat(rejected.reason()).isEqualTo("RejectedBatchException SQLState 22001");
            assertThat(body(rejected)).isEqualTo(UserActivityEventJson.write(poison));
        });
        assertThat(output).contains("user_activity_kafka_record_quarantined topic=user-activity-events partition=0"
                + " offset=11 reason=RejectedBatchException SQLState 22001");
    }

    // в теле записи нулевой знак: PostgreSQL не хранит его в тексте, и прежде карантин не принимал такую
    // запись, останавливая читателя. Тело хранится байтами — как пришло, — а следующая запись пишется
    @Test
    void recordWithANulByteIsQuarantinedAndTheNextOneIsWritten() {
        byte[] damaged = UserActivityEventJson.write(contract(UUID.randomUUID(), "alice"))
                .replaceFirst("\"alice\"", "\"al\u0000ce\"").getBytes(StandardCharsets.UTF_8);
        UserActivityEvent next = contract(UUID.randomUUID(), "bob");

        assertThatCode(() -> consumer.onBatch(List.of(
                record(10, damaged), record(11, UserActivityEventJson.write(next))))).doesNotThrowAnyException();

        assertThat(quarantined()).singleElement().satisfies(rejected -> {
            assertThat(rejected.reason()).isEqualTo("user_activity_event_malformed");
            assertThat(rejected.payload()).containsExactly(damaged);
        });
        verify(store).append(List.of(next));
        verifyNoMoreInteractions(store);
    }

    // в записи по одной карантин не записан: смещение не подтверждается, иначе отвергнутая запись потеряна
    @Test
    void quarantineFailureInsideTheSeparatePassKeepsTheOffsetUncommitted() {
        doThrow(new RejectedBatchException("rejected", null)).when(store).append(any());
        doThrow(new IllegalStateException("database unavailable")).when(quarantine).quarantine(any());

        assertThatThrownBy(() -> consumer.onBatch(List.of(record(10, event(UUID.randomUUID(), "mallory")))))
                .hasMessage("database unavailable");
    }

    // в записи по одной база стала недоступна: это не отказ по содержимому — исключение контейнеру,
    // а уже отвергнутая базой запись успела уйти в карантин
    @Test
    void storeGoingAwayInsideTheSeparatePassIsNotMistakenForContent() {
        UserActivityEvent good = contract(UUID.randomUUID(), "alice");
        UserActivityEvent poison = contract(UUID.randomUUID(), "mallory");
        UserActivityEvent last = contract(UUID.randomUUID(), "bob");
        doThrow(new RejectedBatchException("rejected", null)).when(store).append(org.mockito.ArgumentMatchers.argThat(
                events -> events.size() > 1 || events.get(0).equals(poison)));
        doThrow(new IllegalStateException("database unavailable")).when(store).append(List.of(last));
        List<ConsumerRecord<String, byte[]>> records = List.of(
                record(10, UserActivityEventJson.write(good)), record(11, UserActivityEventJson.write(poison)),
                record(12, UserActivityEventJson.write(last)));

        assertThatThrownBy(() -> consumer.onBatch(records)).hasMessage("database unavailable");

        assertThat(quarantined()).extracting(UserActivityQuarantinePort.Rejected::offset).containsExactly(11L);
        verify(store).append(List.of(good));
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

    /** Тело отвергнутой записи текстом — каким оно пришло в топике. */
    private static String body(UserActivityQuarantinePort.Rejected rejected) {
        return new String(rejected.payload(), StandardCharsets.UTF_8);
    }

    /** Запись с заголовком версии схемы, каким её кладёт в топик адаптер записи. */
    private static ConsumerRecord<String, byte[]> record(long offset, String value) {
        return versioned(offset, UserActivityEvent.SCHEMA_VERSION, value);
    }

    /** То же для тела, заданного байтами: такое в топик кладёт не адаптер записи. */
    private static ConsumerRecord<String, byte[]> record(long offset, byte[] value) {
        ConsumerRecord<String, byte[]> record = new ConsumerRecord<>("user-activity-events", 0, offset, "key", value);
        record.headers().add(KafkaUserActivitySink.SCHEMA_VERSION_HEADER,
                Integer.toString(UserActivityEvent.SCHEMA_VERSION).getBytes(StandardCharsets.UTF_8));
        return record;
    }

    /** Заголовок версии: число — как его ставит адаптер записи, иное — чужая запись, null — без заголовка. */
    private static ConsumerRecord<String, byte[]> versioned(long offset, Object version, String value) {
        ConsumerRecord<String, byte[]> record = new ConsumerRecord<>("user-activity-events", 0, offset, "key",
                value == null ? null : value.getBytes(StandardCharsets.UTF_8));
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
