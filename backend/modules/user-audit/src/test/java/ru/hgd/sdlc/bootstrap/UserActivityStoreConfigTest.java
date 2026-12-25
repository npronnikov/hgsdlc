package ru.hgd.sdlc.bootstrap;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.adapters.kafka.UserActivityKafkaConsumer;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Какие адаптеры хранилища собираются при каких настройках. Брокера нет: контейнер слушателя
 * выключен параметром auto-startup, продюсер подключается к кластеру только при первой отправке.
 */
class UserActivityStoreConfigTest {

    /** Подключение журнала для всех контекстов теста: адаптеры собираются, но к базе не ходят. */
    private static AuditStore auditStore;
    private static final String ARCHIVE_DIR = "/tmp/user-activity-archive-test";

    @BeforeAll
    static void auditStore() {
        auditStore = AuditStore.open(new HikariDataSource());
    }

    @AfterAll
    static void closeAuditStore() {
        auditStore.close();
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withPropertyValues("user-audit.kafka.bootstrap-servers=localhost:19092",
                    "user-audit.kafka.listener.auto-startup=false")
            .withBean(AuditStore.class, () -> auditStore)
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

    /** Архив включается каталогом: бин собирается по заданному каталогу. */
    @Test
    void archiveDirectoryEnablesTheArchive() {
        withArchive("prod").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(UserActivityArchivePort.class);
        });
    }

    /**
     * Контекст с заданным архивом. Бин настроек журнала в этом тесте не привязан к окружению, поэтому
     * каталог архива задаётся прямо в нём — так же его видит фабрика архива в работающем экземпляре.
     */
    private ApplicationContextRunner withArchive(String profile) {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setArchiveDir(ARCHIVE_DIR);
        return new ApplicationContextRunner()
                // условие бина архива читает окружение, а фабрика — бин настроек: заданы оба
                .withPropertyValues("user-audit.kafka.bootstrap-servers=localhost:19092", "user-audit.kafka.listener.auto-startup=false",
                        "spring.profiles.active=" + profile, "user-audit.archive-dir=" + ARCHIVE_DIR)
                .withBean(AuditStore.class, () -> auditStore)
                .withBean(AuditUserActivityProperties.class, () -> properties)
                .withUserConfiguration(UserActivityStoreConfig.class);
    }

    // путь к каталогу архива с кавычкой и с последовательностью SpEL: условие читает значение как есть,
    // экземпляр стартует и архив собирается
    @Test
    void archiveDirectoryWithQuotesAndSpelLookalikeStartsTheContext() {
        withArchiveDirectory(ARCHIVE_DIR + "/it's-#{not-an-expression}");
    }

    // бин создаётся, каталог не трогается: бин настроек и окружение задают каталог по отдельности
    private void withArchiveDirectory(String directory) {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setArchiveDir(directory);
        new ApplicationContextRunner()
                .withPropertyValues("user-audit.kafka.bootstrap-servers=localhost:19092", "user-audit.kafka.listener.auto-startup=false",
                        "user-audit.archive-dir=" + directory)
                .withBean(AuditStore.class, () -> auditStore)
                .withBean(AuditUserActivityProperties.class, () -> properties)
                .withUserConfiguration(UserActivityStoreConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(UserActivityArchivePort.class);
                });
    }

    // пустой или из пробелов каталог — архив не задан, бина нет
    @Test
    void blankArchiveDirectoryMeansNoArchive() {
        runner.withPropertyValues("user-audit.archive-dir=").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(UserActivityArchivePort.class);
        });
        runner.withPropertyValues("user-audit.archive-dir=   ").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(UserActivityArchivePort.class);
        });
    }

    @Test
    void kafkaSinkReplacesTheDatabaseAdapterForThePlatform() {
        runner.withPropertyValues("user-audit.sink=kafka").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(UserActivityEventSink.class);
            assertThat(context.getBean(UserActivityEventSink.class)).isInstanceOf(KafkaUserActivitySink.class);
            assertThat(context).doesNotHaveBean(JdbcUserActivityStore.class);
            assertThat(context).doesNotHaveBean(UserActivityKafkaConsumer.class);
        });
    }

    /** Читатель топика — отдельный процесс (UserActivityKafkaConsumerConfig): настройка площадкой его не включает. */
    @Test
    void thePlatformNeverGetsTheReaderOfTheTopicEvenByTheFormerKey() {
        runner.withPropertyValues("user-audit.kafka.consumer.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(UserActivityKafkaConsumer.class);
            assertThat(context).doesNotHaveBean(ConcurrentKafkaListenerContainerFactory.class);
            assertThat(context).hasSingleBean(JdbcUserActivityStore.class);
        });
        runner.withPropertyValues("user-audit.sink=kafka",
                "user-audit.kafka.consumer.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(UserActivityKafkaConsumer.class);
            assertThat(context).doesNotHaveBean(JdbcUserActivityStore.class);
        });
    }

    /** Существующие поставки: без своего адреса журнала адаптер берёт spring.kafka.bootstrap-servers. */
    @Test
    void kafkaSinkFallsBackToTheSpringKafkaBootstrapServers() {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().getPropertySources()
                        .addFirst(new org.springframework.core.env.SystemEnvironmentPropertySource(
                                "test-systemEnvironment", Map.of("SPRING_KAFKA_BOOTSTRAP_SERVERS", "legacy:9092"))))
                .withPropertyValues("user-audit.kafka.listener.auto-startup=false", "user-audit.sink=kafka")
                .withBean(AuditStore.class, () -> auditStore)
                .withBean(AuditUserActivityProperties.class)
                .withUserConfiguration(UserActivityStoreConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(KafkaUserActivitySink.class);
                    // адрес, с которым адаптер создаёт продюсера, — те же настройки, что собрал UserAuditKafka
                    assertThat(UserAuditKafka.properties(context.getEnvironment()).getBootstrapServers())
                            .isEqualTo(List.of("legacy:9092"));
                    assertThat(UserActivityStoreConfig.KafkaProducer.producerProperties(
                            UserAuditKafka.properties(context.getEnvironment())))
                            .containsEntry(org.apache.kafka.clients.producer.ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
                                    List.of("legacy:9092"));
                });
    }

    // адрес кластера пуст и в блоке журнала, и в spring.kafka — экземпляр не стартует «готовым»
    @Test
    void kafkaSinkRefusesToStartWithoutAnyBootstrapServers() {
        runner.withPropertyValues("user-audit.sink=kafka", "user-audit.kafka.bootstrap-servers=",
                        "spring.kafka.bootstrap-servers=")
                .run(context -> assertThat(context).hasFailed());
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
        Map<String, Object> properties = UserActivityKafkaConsumerConfig.consumerProperties(new KafkaProperties());

        assertThat(properties)
                .containsEntry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
                .containsEntry(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
                .containsEntry(ConsumerConfig.GROUP_ID_CONFIG, "user-activity-audit")
                .containsEntry(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class)
                // тело читается байтами: карантин хранит его как есть
                .containsEntry(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
    }
}
