package ru.hgd.sdlc.bootstrap;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.adapters.kafka.UserActivityKafkaConsumer;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityChain;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Какие адаптеры хранилища собираются при каких настройках. Брокера нет: контейнер слушателя
 * выключен параметром auto-startup, продюсер подключается к кластеру только при первой отправке.
 */
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class UserActivityStoreConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withPropertyValues("spring.kafka.bootstrap-servers=localhost:19092",
                    "spring.kafka.listener.auto-startup=false",
                    "audit.user-activity.chain-key=")
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(AuditUserActivityProperties.class)
            .withUserConfiguration(UserActivityStoreConfig.class);

    @Test
    void byDefaultOnlyTheDatabaseAdapterExists() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(UserActivityEventSink.class);
            assertThat(context.getBean(UserActivityEventSink.class)).isInstanceOf(JdbcUserActivityStore.class);
            assertThat(context).doesNotHaveBean(KafkaUserActivitySink.class);
            assertThat(context).doesNotHaveBean(UserActivityKafkaConsumer.class);
            assertThat(context).doesNotHaveBean(KafkaTemplate.class);
        });
    }

    /** Профиль prod без ключа цепочки: запуск не прерывается, но в журнале приложения остаётся предупреждение. */
    @Test
    void prodProfileWithoutChainKeyLogsOneWarningAndStillStarts(org.springframework.boot.test.system.CapturedOutput output) {
        runner.withPropertyValues("spring.profiles.active=prod").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(JdbcUserActivityChain.class);
            assertThat(output).contains("user_activity_chain_unkeyed");
        });
    }

    @Test
    void prodProfileWithChainKeyAndOtherProfilesStayQuiet(org.springframework.boot.test.system.CapturedOutput output) {
        runner.withPropertyValues("spring.profiles.active=prod", "audit.user-activity.chain-key=key-1").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(output).doesNotContain("user_activity_chain_unkeyed");
        });
        runner.withPropertyValues("spring.profiles.active=test").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(output).doesNotContain("user_activity_chain_unkeyed");
        });
    }

    @Test
    void kafkaSinkReplacesTheDatabaseAdapterForThePlatform() {
        runner.withPropertyValues("audit.user-activity.sink=kafka").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(UserActivityEventSink.class);
            assertThat(context.getBean(UserActivityEventSink.class)).isInstanceOf(KafkaUserActivitySink.class);
            assertThat(context).doesNotHaveBean(JdbcUserActivityStore.class);
            assertThat(context).doesNotHaveBean(UserActivityKafkaConsumer.class);
        });
    }

    @Test
    void consumerStoresToTheDatabaseWhileThePlatformWritesToKafka() {
        runner.withPropertyValues("audit.user-activity.sink=kafka",
                "audit.user-activity.kafka.consumer.enabled=true",
                "audit.user-activity.kafka.topic=audit-test",
                "audit.user-activity.kafka.consumer.group-id=audit-test-group").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasBean("kafkaUserActivitySink");
            assertThat(context).hasBean("jdbcUserActivityStore");
            assertThat(context).hasBean("userActivityKafkaConsumer");
            // площадка (рекордер) получает приоритетный адаптер — Kafka
            assertThat(context.getBean(UserActivityEventSink.class)).isInstanceOf(KafkaUserActivitySink.class);
            assertThat(context.getBean("jdbcUserActivityStore")).isInstanceOf(JdbcUserActivityStore.class);
        });
    }

    @Test
    void consumerCanBeEnabledWhileThePlatformKeepsWritingToItsOwnDatabase() {
        runner.withPropertyValues("audit.user-activity.kafka.consumer.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasBean("jdbcUserActivityStore");
            assertThat(context).hasBean("userActivityKafkaConsumer");
            assertThat(context).doesNotHaveBean(KafkaUserActivitySink.class);
            assertThat(context).hasSingleBean(UserActivityEventSink.class);
        });
    }

    @Test
    void producerWaitsForAllReplicasAndDoesNotDuplicateOnRetry() {
        Map<String, Object> properties = UserActivityStoreConfig.KafkaProducer.producerProperties(new KafkaProperties());

        assertThat(properties)
                .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
                .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true)
                .containsEntry(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class)
                .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        assertThat((int) properties.get(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG)).isLessThanOrEqualTo(20_000);
    }

    @Test
    void consumerCommitsOffsetsOnlyAfterTheBatchIsStored() {
        Map<String, Object> properties = UserActivityStoreConfig.KafkaConsumer.consumerProperties(new KafkaProperties());

        assertThat(properties)
                .containsEntry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
                .containsEntry(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
                .containsEntry(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class)
                .containsEntry(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    }
}
