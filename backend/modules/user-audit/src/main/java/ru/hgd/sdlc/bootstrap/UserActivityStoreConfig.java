package ru.hgd.sdlc.bootstrap;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.core.type.AnnotatedTypeMetadata;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.FileUserActivityArchive;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Адаптеры хранилища журнала действий. Собираются по настройкам:
 * <ul>
 *   <li>{@code user-audit.sink=jdbc} (по умолчанию) — события пишет адаптер записи в базу;</li>
 *   <li>{@code user-audit.sink=kafka} — события публикует адаптер записи в Kafka.</li>
 * </ul>
 * Читатель топика — отдельный процесс (JournalConsumerApplication, UserActivityKafkaConsumerConfig):
 * в контекст ролей он не входит. Соединение с Kafka — стандартные ключи Spring Kafka под
 * {@code user-audit.kafka.*} ({@link UserAuditKafka}).
 */
@Configuration(proxyBeanMethods = false)
public class UserActivityStoreConfig {

    @Bean
    @Conditional(UserActivityStoreConfig.DatabaseStoreNeeded.class)
    public JdbcUserActivityStore jdbcUserActivityStore(AuditStore auditStore) {
        return new JdbcUserActivityStore(auditStore.jdbc(), auditStore.transactions());
    }

    /** Адаптер записи в базу нужен площадке, когда она пишет сама ({@code sink=jdbc} по умолчанию). */
    static final class DatabaseStoreNeeded extends AnyNestedCondition {

        DatabaseStoreNeeded() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(name = "user-audit.sink", havingValue = "jdbc", matchIfMissing = true)
        static final class PlatformWritesToDatabase {
        }
    }

    /** Архив перед удалением включается каталогом; пустое значение — архив не ведётся. */
    @Bean
    @Conditional(UserActivityStoreConfig.ArchiveDirectoryConfigured.class)
    public UserActivityArchivePort userActivityArchivePort(AuditUserActivityProperties auditProperties) {
        return new FileUserActivityArchive(java.nio.file.Path.of(auditProperties.getArchiveDir()));
    }

    /**
     * Каталог архива задан и не пуст. Условие читает значение из окружения напрямую, а не выражением над
     * ним: путь с кавычкой или последовательностью {@code #{} ломал разбор выражения, и экземпляр не стартовал.
     */
    static final class ArchiveDirectoryConfigured implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String directory = context.getEnvironment().getProperty("user-audit.archive-dir");
            return directory != null && !directory.isBlank();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "user-audit.sink", havingValue = "kafka")
    static class KafkaProducer {

        @Bean
        @Primary
        public KafkaUserActivitySink kafkaUserActivitySink(ConfigurableEnvironment environment,
                                                           AuditUserActivityProperties auditProperties) {
            KafkaProperties kafkaProperties = UserAuditKafka.properties(environment);
            List<String> servers = kafkaProperties.getBootstrapServers();
            if (servers == null || servers.isEmpty()) {
                // иначе экземпляр стартует «готовым», а каждый батч журнала падает и теряется
                throw new IllegalStateException("The activity journal sink is kafka, but user-audit.kafka.bootstrap-servers"
                        + " (fallback spring.kafka.bootstrap-servers) is empty: set USER_AUDIT_KAFKA_BOOTSTRAP_SERVERS"
                        + " or SPRING_KAFKA_BOOTSTRAP_SERVERS");
            }
            KafkaTemplate<String, String> template = new KafkaTemplate<>(
                    new DefaultKafkaProducerFactory<>(producerProperties(kafkaProperties)));
            // слушатель продюсера по умолчанию пишет в журнал приложения ключ и начало сообщения при
            // неудачной отправке: сообщение — событие журнала, его содержимое в журнал приложения не пишется
            template.setProducerListener(new org.springframework.kafka.support.ProducerListener<String, String>() {
            });
            return new KafkaUserActivitySink(template, auditProperties.getKafka().getTopic());
        }

        /** Дефолты журнала — те, что можно перекрыть ключами {@code user-audit.kafka.producer.*}. */
        static Map<String, Object> producerProperties(KafkaProperties kafkaProperties) {
            Map<String, Object> properties = new HashMap<>(kafkaProperties.buildProducerProperties(null));
            properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
            // подтверждение всех реплик и идемпотентный продюсер: повтор не даёт дубля в топике;
            // можно перекрыть в user-audit.kafka.producer.properties
            properties.putIfAbsent(ProducerConfig.ACKS_CONFIG, "all");
            properties.putIfAbsent(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
            // нить записи журнала не должна висеть на отказавшем кластере дольше двадцати секунд
            properties.putIfAbsent(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 20_000);
            properties.putIfAbsent(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000);
            properties.putIfAbsent(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000);
            return properties;
        }
    }
}
