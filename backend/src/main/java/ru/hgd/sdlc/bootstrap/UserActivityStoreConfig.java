package ru.hgd.sdlc.bootstrap;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.backoff.ExponentialBackOff;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.adapters.kafka.UserActivityKafkaConsumer;
import ru.hgd.sdlc.adapters.persistence.useractivity.FileUserActivityArchive;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.util.HashMap;
import java.util.Map;

/**
 * Адаптеры хранилища журнала действий. Собираются по настройкам:
 * <ul>
 *   <li>{@code audit.user-activity.sink=jdbc} (по умолчанию) — события пишет адаптер записи в базу;</li>
 *   <li>{@code audit.user-activity.sink=kafka} — события публикует адаптер записи в Kafka;</li>
 *   <li>{@code audit.user-activity.kafka.consumer.enabled=true} — включается адаптер чтения из Kafka:
 *       прочитанные события он кладёт в базу адаптером записи.</li>
 * </ul>
 * Читатель и запись в базу — те же два адаптера, из которых потом собирается отдельный сервис аудита.
 * Соединение с Kafka берётся из стандартных {@code spring.kafka.*}.
 */
@Configuration(proxyBeanMethods = false)
public class UserActivityStoreConfig {

    @Bean
    @Conditional(UserActivityStoreConfig.DatabaseStoreNeeded.class)
    public JdbcUserActivityStore jdbcUserActivityStore(JdbcTemplate jdbcTemplate,
                                                       PlatformTransactionManager transactionManager) {
        return new JdbcUserActivityStore(jdbcTemplate, transactionManager);
    }

    /**
     * Адаптер записи в базу нужен площадке, когда она пишет сама ({@code sink=jdbc} по умолчанию),
     * и читателю топика — всегда, когда тот включён. При {@code sink=kafka} вместе с читателем
     * адаптера два: рекордер получает приоритетный (Kafka), читатель — запись в базу по имени бина.
     */
    static final class DatabaseStoreNeeded extends AnyNestedCondition {

        DatabaseStoreNeeded() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(name = "audit.user-activity.sink", havingValue = "jdbc", matchIfMissing = true)
        static final class PlatformWritesToDatabase {
        }

        @ConditionalOnProperty(name = "audit.user-activity.kafka.consumer.enabled", havingValue = "true")
        static final class ConsumerWritesToDatabase {
        }
    }

    /** Архив перед удалением включается каталогом; пустое значение — архив не ведётся. */
    @Bean
    @ConditionalOnExpression("!'${audit.user-activity.archive-dir:}'.trim().isEmpty()")
    public UserActivityArchivePort userActivityArchivePort(AuditUserActivityProperties auditProperties) {
        return new FileUserActivityArchive(java.nio.file.Path.of(auditProperties.getArchiveDir()));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "audit.user-activity.sink", havingValue = "kafka")
    @EnableConfigurationProperties(KafkaProperties.class)
    static class KafkaProducer {

        @Bean
        @Primary
        public KafkaUserActivitySink kafkaUserActivitySink(KafkaProperties kafkaProperties,
                                                           AuditUserActivityProperties auditProperties) {
            KafkaTemplate<String, String> template = new KafkaTemplate<>(
                    new DefaultKafkaProducerFactory<>(producerProperties(kafkaProperties)));
            return new KafkaUserActivitySink(template, auditProperties.getKafka().getTopic());
        }

        static Map<String, Object> producerProperties(KafkaProperties kafkaProperties) {
            Map<String, Object> properties = new HashMap<>(kafkaProperties.buildProducerProperties(null));
            properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            // подтверждение всех реплик и идемпотентный продюсер: повтор не даёт дубля в топике;
            // можно перекрыть в spring.kafka.producer.properties
            properties.putIfAbsent(ProducerConfig.ACKS_CONFIG, "all");
            properties.putIfAbsent(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
            // нить записи журнала не должна висеть на отказавшем кластере дольше двадцати секунд
            properties.putIfAbsent(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 20_000);
            properties.putIfAbsent(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000);
            properties.putIfAbsent(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000);
            return properties;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "audit.user-activity.kafka.consumer.enabled", havingValue = "true")
    @EnableKafka
    @EnableConfigurationProperties(KafkaProperties.class)
    static class KafkaConsumer {

        @Bean
        public ConcurrentKafkaListenerContainerFactory<String, String> userActivityListenerContainerFactory(
                KafkaProperties kafkaProperties) {
            ConcurrentKafkaListenerContainerFactory<String, String> factory =
                    new ConcurrentKafkaListenerContainerFactory<>();
            factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(consumerProperties(kafkaProperties)));
            factory.setBatchListener(true);
            factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.BATCH);
            factory.setAutoStartup(kafkaProperties.getListener().isAutoStartup());
            // база недоступна — батч повторяется с растущей паузой, но не пропускается
            ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
            backOff.setMaxInterval(60_000L);
            factory.setCommonErrorHandler(new DefaultErrorHandler(backOff));
            return factory;
        }

        @Bean
        public UserActivityKafkaConsumer userActivityKafkaConsumer(
                @Qualifier("jdbcUserActivityStore") UserActivityEventSink store) {
            return new UserActivityKafkaConsumer(store);
        }

        static Map<String, Object> consumerProperties(KafkaProperties kafkaProperties) {
            Map<String, Object> properties = new HashMap<>(kafkaProperties.buildConsumerProperties(null));
            properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            // смещение подтверждается после записи батча в базу; непрочитанное не теряется
            properties.putIfAbsent(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
            properties.putIfAbsent(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            return properties;
        }
    }
}
