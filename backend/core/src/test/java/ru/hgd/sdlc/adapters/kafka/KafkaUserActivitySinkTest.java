package ru.hgd.sdlc.adapters.kafka;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KafkaUserActivitySinkTest {

    private static final String TOPIC = "user-activity-events-test";

    private final KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
    private final KafkaUserActivitySink sink = new KafkaUserActivitySink(template, TOPIC, Duration.ofSeconds(2));

    @Test
    void doesNotShareTheTransactionWithTheBusinessOperation() {
        assertThat(sink.joinsTransaction()).isFalse();
    }

    @Test
    void publishesEveryEventAsContractJsonKeyedByEntity() {
        succeedingSend();
        UserActivityEvent first = event(UUID.randomUUID(), "run", "7f3a9c21", "a.petrov");
        UserActivityEvent second = event(UUID.randomUUID(), null, null, "m.ivanova");

        sink.append(List.of(first, second));

        ArgumentCaptor<ProducerRecord<String, String>> records = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template, times(2)).send(records.capture());
        ProducerRecord<String, String> firstRecord = records.getAllValues().get(0);
        assertThat(firstRecord.topic()).isEqualTo(TOPIC);
        assertThat(firstRecord.key()).isEqualTo("run:7f3a9c21");
        assertThat(firstRecord.headers().lastHeader(KafkaUserActivitySink.SCHEMA_VERSION_HEADER).value())
                .isEqualTo("1".getBytes(StandardCharsets.UTF_8));
        assertThat(UserActivityEventJson.read(firstRecord.value()))
                .isEqualTo(first);
        // без сущности ключ — пользователь: его события остаются в одной партиции
        assertThat(records.getAllValues().get(1).key()).isEqualTo("m.ivanova");
    }

    @Test
    void waitsForTheClusterAcknowledgementBeforeReturning() {
        CompletableFuture<SendResult<String, String>> ack = new CompletableFuture<>();
        when(template.send(any(ProducerRecord.class))).thenReturn(ack);
        UserActivityEvent event = event(UUID.randomUUID(), null, null, "alice");
        Thread sender = Thread.ofPlatform().start(() -> sink.append(List.of(event)));

        await(senderAlive());
        assertThat(sender.isAlive()).isTrue();
        ack.complete(null);

        await(() -> !sender.isAlive());
        assertThat(sender.isAlive()).isFalse();
    }

    @Test
    void deliveryFailureIsReportedToTheCaller() {
        when(template.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("not enough replicas")));

        assertThatThrownBy(() -> sink.append(List.of(event(UUID.randomUUID(), null, null, "alice"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("user_activity_kafka_send_failed")
                .hasMessageContaining("not enough replicas");
    }

    @Test
    void missingAcknowledgementWithinTheTimeoutIsReportedToTheCaller() {
        when(template.send(any(ProducerRecord.class))).thenReturn(new CompletableFuture<>());
        KafkaUserActivitySink impatient = new KafkaUserActivitySink(template, TOPIC, Duration.ofMillis(100));

        assertThatThrownBy(() -> impatient.append(List.of(event(UUID.randomUUID(), null, null, "alice"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("user_activity_kafka_send_failed");
    }

    @Test
    void emptyBatchSendsNothing() {
        sink.append(List.of());
        sink.append(null);

        verify(template, never()).send(any(ProducerRecord.class));
    }

    @Test
    void partitionKeyPrefersTheEntityAndFallsBackToTheUser() {
        assertThat(KafkaUserActivitySink.partitionKey(event(UUID.randomUUID(), "project", "p-1", "alice")))
                .isEqualTo("project:p-1");
        assertThat(KafkaUserActivitySink.partitionKey(event(UUID.randomUUID(), "project", null, "alice")))
                .isEqualTo("alice");
    }

    private void succeedingSend() {
        when(template.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
    }

    private static UserActivityEvent event(UUID id, String entityType, String entityId, String userId) {
        return new UserActivityEvent(null, id, Instant.parse("2026-12-07T10:15:30Z"), userId, userId, "USER_MUTATION",
                "projects.update", entityType, entityId, null, null, "SUCCESS", null, "203.0.113.42", null, "PATCH",
                "/api/projects/p-1", "req-1", 204, null, false, 1, Map.of("changed", "name"), null, null, null, null);
    }

    /** Условие, которое наступает, когда отправитель уже стоит в ожидании подтверждения. */
    private static BooleanSupplier senderAlive() {
        return () -> Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> (thread.getState() == Thread.State.WAITING
                        || thread.getState() == Thread.State.TIMED_WAITING)
                        && Arrays.stream(thread.getStackTrace())
                        .anyMatch(frame -> frame.getMethodName().equals("append")
                                && frame.getClassName().endsWith("KafkaUserActivitySink")));
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertThat(condition.getAsBoolean()).as("условие не наступило за 5 секунд").isTrue();
    }
}
