package ru.hgd.sdlc.adapters.kafka;

import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink.RejectedBatchException;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityQuarantinePort;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.LogFailures;
import ru.hgd.sdlc.application.useractivity.service.UserActivityContractNormalizer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Адаптер чтения событий журнала из Kafka (отдельный процесс, JournalConsumerApplication): проверяет
 * схему записи и кладёт принятые события в базу адаптером записи.
 * <p>
 * Запись неверной схемы — версии, обязательных полей, неизвестных перечислений, любой сбой разбора —
 * и запись, не подготовленную записью (длиннее колонки, с незамаскированным секретом), читатель в таблицу
 * не собирает: она уходит в карантин целиком, с телом как есть, и смещение подтверждается: партиция
 * не останавливается и перепоставки нет. Не записанный карантин — исключение контейнеру: батч будет прочитан снова.
 * <p>
 * Отказ базы бывает двух видов, и различает их само хранилище. Любое исключение, кроме
 * {@link RejectedBatchException}, — недоступность: батч не подтверждается и читается снова, сколько
 * бы ни потребовалось. Пропускать здесь нечего, а вывод о потере по одним лишь отказам записи означал
 * бы потерю корректного события, как только база возвращалась к следующей попытке.
 * {@link RejectedBatchException} — база отвергла батч по содержимому: его записи пишутся по одной,
 * отвергнутая уходит в карантин — она сохранена целиком, и её можно воспроизвести, — а остальные
 * записываются. Вставка идемпотентна по идентификатору, поэтому перечитанный батч не удваивает принятое.
 */
@RequiredArgsConstructor
public class UserActivityKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(UserActivityKafkaConsumer.class);
    /** Ширина столбца причины в таблице карантина: более длинный код база отвергла бы, и карантин не записан. */
    private static final int REASON_MAX_LENGTH = 64;
    /** Версии схемы, которые читатель принимает; заголовок ставит адаптер записи. */
    static final Set<Integer> SUPPORTED_SCHEMA_VERSIONS = Set.of(UserActivityEvent.SCHEMA_VERSION);
    static final String VERSION_MISSING = "schema_version_missing";
    static final String VERSION_UNSUPPORTED = "schema_version_unsupported";

    private final UserActivityEventSink store;
    private final UserActivityQuarantinePort quarantine;
    private final ActivityDetailsSanitizer sanitizer;

    @KafkaListener(id = "userActivityAudit",
            topics = "${user-audit.kafka.topic:user-activity-events}",
            containerFactory = "userActivityListenerContainerFactory",
            batch = "true")
    public void onBatch(List<ConsumerRecord<String, byte[]>> records) {
        List<Parsed> events = new ArrayList<>(records.size());
        for (ConsumerRecord<String, byte[]> record : records) {
            byte[] payload = record.value() == null ? new byte[0] : record.value();
            try {
                events.add(new Parsed(record, accepted(record, payload), payload));
            } catch (RuntimeException rejected) {
                // карантин недоступен — исключение уходит контейнеру, и батч будет прочитан снова
                quarantine.quarantine(rejectedRecord(record, reasonCode(rejected), payload));
                log.error("user_activity_kafka_record_quarantined topic={} partition={} offset={} reason={}",
                        record.topic(), record.partition(), record.offset(), reasonCode(rejected));
            }
        }
        if (events.isEmpty()) {
            return;
        }
        RuntimeException failure = append(events.stream().map(Parsed::event).toList());
        if (failure == null) {
            return;
        }
        log.error("user_activity_kafka_store_write_failed events={} first_offset={} last_offset={}",
                events.size(), events.get(0).record().offset(), events.get(events.size() - 1).record().offset(),
                LogFailures.safe(failure));
        if (!(failure instanceof RejectedBatchException)) {
            // база недоступна: батч не подтверждается и будет прочитан снова — контейнер повторит его с паузой
            throw failure;
        }
        appendSeparately(events);
    }

    /** Заголовок версии схемы, разбор контракта и проверка, что событие готово к записи как есть. */
    private UserActivityEvent accepted(ConsumerRecord<String, byte[]> record, byte[] payload) {
        requireSupportedSchemaVersion(record);
        UserActivityEvent event = UserActivityEventJson.read(new String(payload, StandardCharsets.UTF_8));
        return UserActivityContractNormalizer.requireStorable(event, sanitizer);
    }

    /** Заголовок обязателен: его нет — одна причина, версия вне поддерживаемых — другая. */
    private static void requireSupportedSchemaVersion(ConsumerRecord<String, byte[]> record) {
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

    /**
     * База отвергла батч по содержимому: записи пишутся по одной. Отвергнутая базой уходит в карантин
     * с кодом причины. Отказ по другой причине — исключение контейнеру: база недоступна, батч будет
     * прочитан снова, а принятые записи повторно не добавляются.
     */
    private void appendSeparately(List<Parsed> events) {
        for (Parsed parsed : events) {
            try {
                store.append(List.of(parsed.event()));
            } catch (RejectedBatchException rejected) {
                quarantine.quarantine(rejectedRecord(parsed.record(), LogFailures.code(rejected), parsed.payload()));
                log.error("user_activity_kafka_record_quarantined topic={} partition={} offset={} reason={}",
                        parsed.record().topic(), parsed.record().partition(), parsed.record().offset(),
                        LogFailures.code(rejected));
            }
        }
    }

    /** Одна попытка, без ручных повторов: паузу и число попыток ведёт контейнер. null — батч принят. */
    private RuntimeException append(List<UserActivityEvent> events) {
        try {
            store.append(events);
            return null;
        } catch (RuntimeException storeFailure) {
            return storeFailure;
        }
    }

    /**
     * Отвергнутая запись топика: где она лежит, код причины и тело как есть — байтами, как оно пришло.
     * По телу восстановят, что именно не приняли.
     */
    private static UserActivityQuarantinePort.Rejected rejectedRecord(ConsumerRecord<String, byte[]> record,
                                                                      String reason, byte[] payload) {
        String code = reason.length() > REASON_MAX_LENGTH ? reason.substring(0, REASON_MAX_LENGTH) : reason;
        return new UserActivityQuarantinePort.Rejected(record.topic(), record.partition(), record.offset(), code, payload);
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

    private record Parsed(ConsumerRecord<String, byte[]> record, UserActivityEvent event, byte[] payload) {
    }
}
