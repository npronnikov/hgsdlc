package ru.hgd.sdlc.bootstrap;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.ObjectProvider;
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
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.backoff.ExponentialBackOff;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.adapters.kafka.UserActivityKafkaConsumer;
import ru.hgd.sdlc.adapters.persistence.useractivity.FileUserActivityArchive;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityChain;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityRowHash;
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

    private static final Logger log = LoggerFactory.getLogger(UserActivityStoreConfig.class);

    /**
     * Цепочка строк журнала: голова для адаптера записи, отметки удалённых строк для очистки и сверка
     * целостности. Нужна везде, где есть адаптер записи в базу.
     */
    @Bean
    @Conditional(UserActivityStoreConfig.DatabaseStoreNeeded.class)
    public JdbcUserActivityChain jdbcUserActivityChain(JdbcTemplate jdbcTemplate,
                                                       PlatformTransactionManager transactionManager,
                                                       ObjectProvider<AuditUserActivityProperties> auditProperties,
                                                       Environment environment) {
        AuditUserActivityProperties properties = auditProperties.getIfAvailable(AuditUserActivityProperties::new);
        warnIfUnkeyed(environment);
        return new JdbcUserActivityChain(jdbcTemplate, transactionManager,
                new UserActivityRowHash(properties.getChainKey(), properties.getChainPreviousKeys()));
    }

    /**
     * С профилем {@code prod} и без ключа хеш строк — SHA-256, который пересчитает всякий, у кого есть
     * запись в базу. Запуск не прерывается: экземпляры обязаны работать и с чем есть, но в журнал
     * приложения пишется одно предупреждение.
     */
    static void warnIfUnkeyed(Environment environment) {
        // ключ читается из окружения, а не из бина настроек: бин может отсутствовать или быть не привязанным
        String key = environment.getProperty("audit.user-activity.chain-key");
        if ((key == null || key.isBlank()) && environment.acceptsProfiles(Profiles.of("prod"))) {
            log.warn("user_activity_chain_unkeyed reason=no_chain_key profile=prod "
                    + "hint=rows are hashed with plain SHA-256 that anyone with database write access can recompute; "
                    + "set AUDIT_USER_ACTIVITY_CHAIN_KEY the same on every instance");
        }
    }

    @Bean
    @Conditional(UserActivityStoreConfig.DatabaseStoreNeeded.class)
    public JdbcUserActivityStore jdbcUserActivityStore(JdbcTemplate jdbcTemplate,
                                                       PlatformTransactionManager transactionManager,
                                                       JdbcUserActivityChain chain) {
        return new JdbcUserActivityStore(jdbcTemplate, transactionManager, chain);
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
            // база недоступна — батч повторяется с растущей паузой, но не пропускается; запись, которую база
            // отвергает всегда, пропускает сам читатель после нескольких попыток (UserActivityKafkaConsumer)
            ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
            backOff.setMaxInterval(60_000L);
            factory.setCommonErrorHandler(new DefaultErrorHandler(backOff));
            return factory;
        }

        @Bean
        public UserActivityKafkaConsumer userActivityKafkaConsumer(
                @Qualifier("jdbcUserActivityStore") UserActivityEventSink store,
                AuditUserActivityProperties auditProperties) {
            return new UserActivityKafkaConsumer(store, auditProperties.getSourceNode());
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
