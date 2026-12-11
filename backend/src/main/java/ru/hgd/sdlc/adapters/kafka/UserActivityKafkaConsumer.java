package ru.hgd.sdlc.adapters.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.util.ArrayList;
import java.util.List;

/**
 * Адаптер чтения событий журнала из Kafka: читает батч сообщений топика и кладёт события в базу
 * адаптером записи. Это вторая половина будущего отдельного сервиса аудита: площадка пишет
 * в топик, сервис читает и хранит. Повторная доставка безопасна — запись в базу идемпотентна.
 * <p>
 * Битое или чужое сообщение не останавливает партицию: оно пропускается и журналируется по
 * смещению (без тела — в топик теоретически могло попасть что угодно). Если база недоступна,
 * батч не подтверждается и будет прочитан заново.
 */
public class UserActivityKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(UserActivityKafkaConsumer.class);

    private final UserActivityEventSink store;

    public UserActivityKafkaConsumer(UserActivityEventSink store) {
        this.store = store;
    }

    @KafkaListener(id = "userActivityAudit",
            topics = "${audit.user-activity.kafka.topic:user-activity-events}",
            groupId = "${audit.user-activity.kafka.consumer.group-id:user-activity-audit}",
            containerFactory = "userActivityListenerContainerFactory",
            batch = "true")
    public void onBatch(List<ConsumerRecord<String, String>> records) {
        List<UserActivityEvent> events = new ArrayList<>(records.size());
        for (ConsumerRecord<String, String> record : records) {
            try {
                events.add(UserActivityEventJson.read(record.value()));
            } catch (IllegalArgumentException ex) {
                log.error("user_activity_kafka_record_skipped topic={} partition={} offset={} reason={}",
                        record.topic(), record.partition(), record.offset(), ex.getMessage());
            }
        }
        if (!events.isEmpty()) {
            try {
                store.append(events);
            } catch (RuntimeException storeFailure) {
                // иначе отказ виден только когда исчерпаны повторы контейнера
                log.error("user_activity_kafka_store_write_failed events={} first_offset={} last_offset={}",
                        events.size(), records.get(0).offset(), records.get(records.size() - 1).offset(), storeFailure);
                throw storeFailure;
            }
        }
    }
}
