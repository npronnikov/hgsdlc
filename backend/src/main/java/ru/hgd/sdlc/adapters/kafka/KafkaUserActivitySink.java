package ru.hgd.sdlc.adapters.kafka;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Адаптер записи событий журнала в Kafka: публикует контракт события JSON-строкой в топик.
 * Не разделяет транзакцию с бизнес-операцией, поэтому доказательные события приходят сюда
 * после коммита. Возвращает управление только после подтверждения кластера: отказ Kafka —
 * исключение, и событие учитывается вызывающим как незаписанное.
 * Ключ сообщения держит события одной сущности (или одного пользователя) в одной партиции —
 * порядок внутри батча сохраняется.
 */
public class KafkaUserActivitySink implements UserActivityEventSink {

    static final String SCHEMA_VERSION_HEADER = "x-schema-version";
    static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofSeconds(30);

    private final KafkaTemplate<String, String> template;
    private final String topic;
    private final Duration sendTimeout;

    public KafkaUserActivitySink(KafkaTemplate<String, String> template, String topic) {
        this(template, topic, DEFAULT_SEND_TIMEOUT);
    }

    public KafkaUserActivitySink(KafkaTemplate<String, String> template, String topic, Duration sendTimeout) {
        this.template = template;
        this.topic = topic;
        this.sendTimeout = sendTimeout;
    }

    @Override
    public void append(List<UserActivityEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>(events.size());
        try {
            for (UserActivityEvent event : events) {
                ProducerRecord<String, String> record = new ProducerRecord<>(topic, partitionKey(event),
                        UserActivityEventJson.write(event));
                record.headers().add(SCHEMA_VERSION_HEADER,
                        Integer.toString(event.schemaVersion()).getBytes(StandardCharsets.UTF_8));
                sends.add(template.send(record));
            }
            for (CompletableFuture<SendResult<String, String>> send : sends) {
                send.get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("user_activity_kafka_send_interrupted events=" + events.size(), ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new IllegalStateException("user_activity_kafka_send_failed events=" + events.size()
                    + " topic=" + topic + " reason=" + reason(ex), ex);
        }
    }

    /** Сущность важнее: история одной сущности читается по порядку даже у разных пользователей. */
    static String partitionKey(UserActivityEvent event) {
        if (event.entityType() != null && event.entityId() != null) {
            return event.entityType() + ":" + event.entityId();
        }
        return event.userId();
    }

    private static String reason(Throwable failure) {
        Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
        while (cause != null && cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause == null
                ? failure.getClass().getSimpleName()
                : cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }
}
