package ru.hgd.sdlc.adapters.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Адаптер чтения событий журнала из Kafka: читает батч сообщений топика и кладёт события в базу
 * адаптером записи. Это вторая половина будущего отдельного сервиса аудита: площадка пишет
 * в топик, сервис читает и хранит. Повторная доставка безопасна — запись в базу идемпотентна.
 * <p>
 * Битое или чужое сообщение не останавливает партицию: оно пропускается и журналируется по
 * смещению (без тела — в топик теоретически могло попасть что угодно). Если база недоступна,
 * батч не подтверждается и будет прочитан заново. Запись, которую база отвергает всегда
 * (поле, невозможное в таблице), тоже не останавливает партицию: после нескольких неудачных
 * попыток записать батч целиком записи пишутся по одной, и отвергнутую база запись пропускается
 * с отчётом о потере в журнале читателя.
 */
public class UserActivityKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(UserActivityKafkaConsumer.class);
    /** Сколько раз один и тот же батч может не записаться целиком, прежде чем записи пишутся по одной. */
    static final int WHOLE_BATCH_ATTEMPTS = 3;
    /** Сколько раз одна запись пишется отдельно, прежде чем база считается отвергнувшей её. */
    static final int SINGLE_RECORD_ATTEMPTS = 3;
    private static final int ERROR_MESSAGE_LIMIT = 500;
    private static final String SYSTEM_ACTOR = "system";

    private final UserActivityEventSink store;
    private final String sourceNode;
    /** Число неудач подряд для батча, начинающегося с данного смещения партиции. */
    private final Map<TopicPartition, BatchFailure> failing = new HashMap<>();

    public UserActivityKafkaConsumer(UserActivityEventSink store) {
        this(store, null);
    }

    public UserActivityKafkaConsumer(UserActivityEventSink store, String sourceNode) {
        this.store = store;
        this.sourceNode = sourceNode;
    }

    @KafkaListener(id = "userActivityAudit",
            topics = "${audit.user-activity.kafka.topic:user-activity-events}",
            groupId = "${audit.user-activity.kafka.consumer.group-id:user-activity-audit}",
            containerFactory = "userActivityListenerContainerFactory",
            batch = "true")
    public void onBatch(List<ConsumerRecord<String, String>> records) {
        List<Parsed> events = new ArrayList<>(records.size());
        for (ConsumerRecord<String, String> record : records) {
            try {
                events.add(new Parsed(record, UserActivityEventJson.read(record.value())));
            } catch (IllegalArgumentException ex) {
                log.error("user_activity_kafka_record_skipped topic={} partition={} offset={} reason={}",
                        record.topic(), record.partition(), record.offset(), ex.getMessage());
            }
        }
        if (events.isEmpty()) {
            return;
        }
        ConsumerRecord<String, String> first = records.get(0);
        TopicPartition partition = new TopicPartition(first.topic(), first.partition());
        RuntimeException failure = append(events.stream().map(Parsed::event).toList(), 1);
        if (failure == null) {
            failing.remove(partition);
            return;
        }
        // иначе отказ виден только когда контейнером исчерпаны все повторы
        log.error("user_activity_kafka_store_write_failed events={} first_offset={} last_offset={}",
                events.size(), records.get(0).offset(), records.get(records.size() - 1).offset(), failure);
        if (countFailure(partition, records.get(0).offset()) < WHOLE_BATCH_ATTEMPTS) {
            throw failure;
        }
        writeSeparately(events);
    }

    private int countFailure(TopicPartition partition, long firstOffset) {
        BatchFailure previous = failing.get(partition);
        // другой батч — счёт заново
        BatchFailure current = previous != null && previous.firstOffset == firstOffset
                ? new BatchFailure(firstOffset, previous.attempts + 1)
                : new BatchFailure(firstOffset, 1);
        failing.put(partition, current);
        return current.attempts;
    }

    /**
     * Батч не записывается целиком несколько раз подряд: возможно, в нём запись, которую база отвергает
     * всегда. Записи пишутся по одной: принятые остаются, отвергнутая пропускается — но только если журнал
     * принял сообщение о её потере. Пока журнал не принимает и его, хранилище недоступно, и батч будет
     * прочитан снова целиком; повторная запись принятых строк ничего не добавляет.
     */
    private void writeSeparately(List<Parsed> events) {
        for (Parsed parsed : events) {
            RuntimeException failure = append(List.of(parsed.event()), SINGLE_RECORD_ATTEMPTS);
            if (failure == null) {
                continue;
            }
            String reason = firstLine(failure.getMessage());
            UserActivityEvent report = lostReport(parsed.record(), reason);
            if (append(List.of(report), 1) != null) {
                // журнал не принимает и отчёт о потере: хранилищу недоступно, пропускать записи рано
                throw failure;
            }
            log.error("user_activity_kafka_record_skipped topic={} partition={} offset={} id={} reason={}",
                    parsed.record().topic(), parsed.record().partition(), parsed.record().offset(),
                    parsed.event().id(), reason);
        }
        failing.clear();
    }

    /** До {@code attempts} попыток; null — батч принят, иначе последнее исключение хранилища. */
    private RuntimeException append(List<UserActivityEvent> events, int attempts) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                store.append(events);
                return null;
            } catch (RuntimeException storeFailure) {
                last = storeFailure;
            }
        }
        return last;
    }

    /**
     * Отчёт о потере — строка журнала читателя: его журнал и есть то, что остаётся от отвергнутой записи.
     * Идентификатор выводится из смещения: повторная обработка того же сообщения не пишет второй отчёт.
     * Тело записи в отчёт не попадает.
     */
    private UserActivityEvent lostReport(ConsumerRecord<String, String> record, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("source", "kafka");
        details.put("topic", record.topic());
        details.put("partition", record.partition());
        details.put("offset", record.offset());
        details.put("lost_events", 1);
        details.put("error", reason);
        UUID id = UUID.nameUUIDFromBytes(("user-activity-lost:" + record.topic() + ":" + record.partition() + ":"
                + record.offset()).getBytes(StandardCharsets.UTF_8));
        return new UserActivityEvent(null, id, Instant.now(), SYSTEM_ACTOR, SYSTEM_ACTOR, "AUDIT_DELIVERY_FAILED",
                "audit.delivery_lost", "user_activity", null, null, null, "FAILURE", "events_lost", null, null, null,
                null, null, null, SYSTEM_ACTOR, false, 1, details, null, null, sourceNode, reason);
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int lineEnd = message.indexOf('\n');
        String line = lineEnd < 0 ? message : message.substring(0, lineEnd);
        return line.length() > ERROR_MESSAGE_LIMIT ? line.substring(0, ERROR_MESSAGE_LIMIT) : line;
    }

    private record Parsed(ConsumerRecord<String, String> record, UserActivityEvent event) {
    }

    private record BatchFailure(long firstOffset, int attempts) {
    }
}
