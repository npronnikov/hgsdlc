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
    private final UserActivityKafkaConsumer consumer = new UserActivityKafkaConsumer(store);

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
