package ru.hgd.sdlc.adapters.kafka;

import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityQuarantinePort;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.LogFailures;
import ru.hgd.sdlc.application.useractivity.service.UserActivityContractNormalizer;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Адаптер чтения событий журнала из Kafka (отдельный процесс, JournalConsumerApplication): проверяет
 * схему записи и кладёт принятые события в базу адаптером записи. Запись неверной схемы — версия,
 * обязательные поля, неизвестные перечисления, любой сбой разбора — уходит в карантин со своим кодом
 * причины, и смещение подтверждается: партиция не останавливается и перепоставки нет.
 * Если база недоступна, батч не подтверждается и будет прочитан заново; запись, которую база отвергает
 * всегда, после нескольких неудачных попыток пропускается с отчётом о потере в журнале читателя.
 */
@RequiredArgsConstructor
public class UserActivityKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(UserActivityKafkaConsumer.class);
    private static final String SYSTEM_ACTOR = "system";
    /** Версии схемы, которые читатель принимает; заголовок ставит адаптер записи. */
    static final Set<Integer> SUPPORTED_SCHEMA_VERSIONS = Set.of(UserActivityEvent.SCHEMA_VERSION);
    static final String VERSION_MISSING = "schema_version_missing";
    static final String VERSION_UNSUPPORTED = "schema_version_unsupported";

    private final UserActivityEventSink store;
    private final UserActivityQuarantinePort quarantine;
    private final ActivityDetailsSanitizer sanitizer;
    private final String sourceNode;
    /** Число неудач подряд для батча, начинающегося с данного смещения партиции. */
    private final Map<TopicPartition, BatchFailure> failing = new HashMap<>();

    @KafkaListener(id = "userActivityAudit",
            topics = "${user-audit.kafka.topic:user-activity-events}",
            containerFactory = "userActivityListenerContainerFactory",
            batch = "true")
    public void onBatch(List<ConsumerRecord<String, String>> records) {
        List<Parsed> events = new ArrayList<>(records.size());
        for (ConsumerRecord<String, String> record : records) {
            try {
                events.add(new Parsed(record, accepted(record)));
            } catch (RuntimeException rejected) {
                // карантин недоступен — исключение уходит контейнеру, и батч будет прочитан снова
                quarantine.quarantine(rejectedRecord(record, reasonCode(rejected)));
                log.error("user_activity_kafka_record_quarantined topic={} partition={} offset={} reason={}",
                        record.topic(), record.partition(), record.offset(), reasonCode(rejected));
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
                events.size(), records.get(0).offset(), records.get(records.size() - 1).offset(),
                LogFailures.safe(failure));
        if (countFailure(partition, records.get(0).offset()) < AuditJournalDefaults.Kafka.WHOLE_BATCH_ATTEMPTS) {
            throw failure;
        }
        writeSeparately(events);
    }

    /** Заголовок версии схемы, разбор контракта и тот же путь, что у захвата по HTTP: фабрика события и маскировка. */
    private UserActivityEvent accepted(ConsumerRecord<String, String> record) {
        requireSupportedSchemaVersion(record);
        UserActivityEvent event = UserActivityEventJson.read(record.value());
        return UserActivityContractNormalizer.normalize(event, sanitizer);
    }

    /** Заголовок обязателен: его нет — одна причина, версия вне поддерживаемых — другая. */
    private static void requireSupportedSchemaVersion(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(KafkaUserActivitySink.SCHEMA_VERSION_HEADER);
        if (header == null) {
            throw new IllegalArgumentException(VERSION_MISSING);
        }
        boolean supported = false;
        try {
            supported = SUPPORTED_SCHEMA_VERSIONS.contains(
                    Integer.parseInt(new String(header.value(), StandardCharsets.UTF_8).strip()));
        } catch (RuntimeException unparsable) {
            // не число или без значения: та же причина, что у неподдерживаемой версии
        }
        if (!supported) {
            throw new IllegalArgumentException(VERSION_UNSUPPORTED);
        }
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
            RuntimeException failure = append(List.of(parsed.event()), AuditJournalDefaults.Kafka.SINGLE_RECORD_ATTEMPTS);
            if (failure == null) {
                continue;
            }
            String reason = firstLine(failure.getMessage());
            UserActivityEvent report = lostReport(parsed.record(), reason);
            if (append(List.of(report), 1) != null) {
                // журнал не принимает и отчёт о потере: хранилищу недоступно, пропускать записи рано
                throw failure;
            }
            // смещение, тип и код отказа: текст причины уходит только в отчёт о потере — событием журнала
            log.error("user_activity_kafka_record_skipped topic={} partition={} offset={} type={} error={}",
                    parsed.record().topic(), parsed.record().partition(), parsed.record().offset(),
                    parsed.event().eventType(), LogFailures.code(failure));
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

    /** Отвергнутая запись топика: тело как есть — по нему восстановят, что именно не принято. */
    private static UserActivityQuarantinePort.Rejected rejectedRecord(ConsumerRecord<String, String> record,
                                                                      String reason) {
        return new UserActivityQuarantinePort.Rejected(record.topic(), record.partition(), record.offset(), reason,
                record.value());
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

    /**
     * Код причины — текст разбора до двоеточия: в полном тексте приводится значение, которое не разобралось.
     * У неожиданного сбоя кода нет: остаётся имя исключения.
     */
    private static String reasonCode(RuntimeException rejected) {
        String message = rejected instanceof IllegalArgumentException ? rejected.getMessage() : null;
        if (message == null || message.isBlank()) {
            return rejected.getClass().getSimpleName();
        }
        int codeEnd = message.indexOf(':');
        return (codeEnd < 0 ? message : message.substring(0, codeEnd)).strip();
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int lineEnd = message.indexOf('\n');
        String line = lineEnd < 0 ? message : message.substring(0, lineEnd);
        return line.length() > AuditJournalDefaults.Kafka.LOG_ERROR_MESSAGE_LENGTH ? line.substring(0, AuditJournalDefaults.Kafka.LOG_ERROR_MESSAGE_LENGTH) : line;
    }

    private record Parsed(ConsumerRecord<String, String> record, UserActivityEvent event) {
    }

    private record BatchFailure(long firstOffset, int attempts) {
    }
}
