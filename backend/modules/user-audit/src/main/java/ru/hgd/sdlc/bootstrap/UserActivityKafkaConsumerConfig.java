package ru.hgd.sdlc.bootstrap;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import ru.hgd.sdlc.adapters.kafka.UserActivityKafkaConsumer;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityQuarantine;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityQuarantinePort;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;

import org.springframework.core.env.ConfigurableEnvironment;

import java.util.HashMap;
import java.util.Map;

/**
 * Читатель топика журнала — отдельный процесс ({@link JournalConsumerApplication}): без входящего API читает
 * топик, проверяет схему записи и кладёт события в базу журнала. В контекст ролей не входит.
 */
@Configuration(proxyBeanMethods = false)
@EnableKafka
@Import(DefaultActivityDetailsSanitizer.class)
public class UserActivityKafkaConsumerConfig {

    /** Группа потребителя читателя, пока {@code user-audit.kafka.consumer.group-id} не задан. */
    static final String DEFAULT_GROUP_ID = "user-activity-audit";

    /** Читатель пишет в базу тем же адаптером записи, что и площадка. */
    @Bean
    public JdbcUserActivityStore journalConsumerStore(AuditStore auditStore) {
        return new JdbcUserActivityStore(auditStore.jdbc(), auditStore.transactions());
    }

    /** Карантин: запись, которую не приняла схема, сохраняется здесь вместо таблицы событий. */
    @Bean
    public UserActivityQuarantinePort userActivityQuarantine(AuditStore auditStore) {
        return new JdbcUserActivityQuarantine(auditStore);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> userActivityListenerContainerFactory(
            ConfigurableEnvironment environment) {
        KafkaProperties kafkaProperties = UserAuditKafka.properties(environment);
        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(consumerProperties(kafkaProperties)));
        factory.setBatchListener(true);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.BATCH);
        factory.setAutoStartup(kafkaProperties.getListener().isAutoStartup());
        // база недоступна — батч повторяется с растущей паузой, но не пропускается; запись неверной схемы
        // не доходит сюда: она уходит в карантин и смещение подтверждается (UserActivityKafkaConsumer)
        ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
        backOff.setMaxInterval(60_000L);
        factory.setCommonErrorHandler(new DefaultErrorHandler(backOff));
        return factory;
    }

    @Bean
    public UserActivityKafkaConsumer userActivityKafkaConsumer(
            @org.springframework.beans.factory.annotation.Qualifier("journalConsumerStore") JdbcUserActivityStore store,
                                                               UserActivityQuarantinePort quarantine,
                                                               ActivityDetailsSanitizer sanitizer,
                                                               AuditUserActivityProperties auditProperties) {
        return new UserActivityKafkaConsumer(store, quarantine, sanitizer, auditProperties.getSourceNode());
    }

    static Map<String, Object> consumerProperties(KafkaProperties kafkaProperties) {
        Map<String, Object> properties = new HashMap<>(kafkaProperties.buildConsumerProperties(null));
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        // смещение подтверждается после записи батча в базу; непрочитанное не теряется
        properties.putIfAbsent(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.putIfAbsent(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        // группа читателя по умолчанию; перекрывается ключом user-audit.kafka.consumer.group-id
        properties.putIfAbsent(ConsumerConfig.GROUP_ID_CONFIG, DEFAULT_GROUP_ID);
        return properties;
    }
}
