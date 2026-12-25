package ru.hgd.sdlc.application.useractivity.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.adapters.kafka.UserActivityKafkaConsumer;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.bootstrap.JournalConsumerApplication;
import ru.hgd.sdlc.bootstrap.UserActivityKafkaConsumerConfig;
import ru.hgd.sdlc.bootstrap.UserAuditKafka;
import ru.hgd.sdlc.bootstrap.UserActivityStoreConfig;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Привязка настроек журнала (префикс {@code user-audit}) к переменным окружения без общего application.yml:
 * дефолты задаёт сам класс, а имя переменной Spring Boot сопоставляет с ключом. Каждая переменная из
 * deploy/compose.prod.yml и документации проверяется одна, без моста в файле. Kafka журнала — стандартные
 * ключи Spring Kafka ({@code user-audit.kafka.*}); база журнала — мосты к {@code USER_AUDIT_DB_*} в файле
 * площадки и в отдельном процессе читателя.
 */
class AuditUserActivityPropertiesBindingTest {

    private static final String VARIABLE = "USER_AUDIT_TRUSTED_PROXIES";
    private static final Bindable<AuditUserActivityProperties> TARGET = Bindable.of(AuditUserActivityProperties.class);

    /** Подключение журнала для контекстов с адаптерами хранилища: адаптеры собираются, но к базе не ходят. */
    private static AuditStore auditStore;

    @BeforeAll
    static void auditStore() {
        auditStore = AuditStore.open(new HikariDataSource());
    }

    @AfterAll
    static void closeAuditStore() {
        auditStore.close();
    }

    @Test
    void trustedProxiesAreEmptyByDefault() {
        AuditUserActivityProperties properties = bind();

        assertThat(properties.getTrustedProxies()).isEmpty();
        assertThat(properties.getApiKeyCoalesceSeconds()).isEqualTo(60);
        // год для каждого типа: журнал переживает инцидент, о котором узнают не сразу
        for (ActivityCategory category : ActivityCategory.values()) {
            assertThat(properties.defaultsFor(category).getRetentionDays())
                    .as(category.key()).isEqualTo(365);
        }
    }

    @Test
    void journalPolicyIsNotEmptyByDefault() {
        AuditUserActivityProperties properties = bind();

        // обязательны все категории, кроме ассистента; просмотры записываются
        assertThat(properties.getMandatoryCategories()).containsExactlyInAnyOrder(
                ActivityCategory.AUTH, ActivityCategory.USER_MUTATION,
                ActivityCategory.USER_VIEW, ActivityCategory.ADMIN,
                ActivityCategory.EXPORT, ActivityCategory.API_KEY_USED, ActivityCategory.SYSTEM);
        assertThat(properties.isMandatory(ActivityCategory.ASSISTANT)).isFalse();
        assertThat(properties.getMinRetentionDays()).isEqualTo(365);
        assertThat(properties.retentionFloorDays(90)).isEqualTo(365);
        for (ActivityCategory category : ActivityCategory.values()) {
            assertThat(properties.defaultsFor(category).isEnabled()).as(category.key()).isTrue();
        }
        assertThat(properties.getArchiveDir()).isEmpty();
        assertThat(properties.getStorageMaxRows()).isZero();
        assertThat(properties.getStorageWarnPercent()).isEqualTo(80);
        assertThat(properties.getStorageForcePercent()).isEqualTo(95);
    }

    /** Дефолты задаёт сам класс, литерально: контекст без application.yml ведёт себя как площадка с файлом. */
    @Test
    void classCarriesEveryDefaultOfTheJournal() {
        AuditUserActivityProperties properties = bind();

        assertThat(properties.getQueueCapacity()).isEqualTo(10_000);
        assertThat(properties.getBatchMaxSize()).isEqualTo(500);
        // умолчания, зависящие от профиля, код оставляет незаданными: с prod — строго, без него — свободно
        assertThat(properties.getPurgeWithoutArchive()).isNull();
        assertThat(properties.getAllowEmptyMandatoryCategories()).isNull();
        assertThat(properties.getJobLeaseSeconds()).isEqualTo(600);
        assertThat(properties.getShutdownFlushMillis()).isEqualTo(10_000);
        // байндер без файла не меняет в экземпляре, который код создал сам, ни одного значения
        assertThat(properties).usingRecursiveComparison().isEqualTo(new AuditUserActivityProperties());
    }

    @Test
    void emptyVariablesRemoveTheDefaultPolicy() {
        AuditUserActivityProperties properties = bind(environment(Map.of(
                "USER_AUDIT_MANDATORY_CATEGORIES", "",
                "USER_AUDIT_MIN_RETENTION_DAYS", "0")));

        assertThat(properties.getMandatoryCategories()).isEmpty();
        assertThat(properties.isMandatory(ActivityCategory.AUTH)).isFalse();
        assertThat(properties.getMinRetentionDays()).isZero();
    }

    @Test
    void journalPolicyVariablesUsedInDeployAndDocsAreRead() {
        AuditUserActivityProperties properties = bind(environment(Map.of(
                "USER_AUDIT_MANDATORY_CATEGORIES", "user-view,auth",
                "USER_AUDIT_MIN_RETENTION_DAYS", "180",
                "USER_AUDIT_ARCHIVE_DIR", "/var/lib/hgsdlc/audit-archive",
                "USER_AUDIT_STORAGE_MAX_ROWS", "50000000",
                "USER_AUDIT_SOURCE_NODE", "backend-2")));

        assertThat(properties.isMandatory(ActivityCategory.USER_VIEW)).isTrue();
        assertThat(properties.isMandatory(ActivityCategory.AUTH)).isTrue();
        assertThat(properties.isMandatory(ActivityCategory.ADMIN)).isFalse();
        assertThat(properties.retentionFloorDays(90)).isEqualTo(180);
        assertThat(properties.retentionFloorDays(365)).isEqualTo(365);
        assertThat(properties.getArchiveDir()).isEqualTo("/var/lib/hgsdlc/audit-archive");
        assertThat(properties.getStorageMaxRows()).isEqualTo(50_000_000L);
        assertThat(properties.getSourceNode()).isEqualTo("backend-2");
    }

    /** Умолчание двух переключателей зависит от профиля, поэтому задано кодом: в prod — строго, вне prod — свободно. */
    @Test
    void profileDependentSwitchesDefaultToStrictInProdAndLooseElsewhere() {
        AuditUserActivityProperties properties = bind();

        assertThat(properties.effectivePurgeWithoutArchive(true)).as("prod without an archive keeps expired rows").isFalse();
        assertThat(properties.effectivePurgeWithoutArchive(false)).isTrue();
        assertThat(properties.effectiveAllowEmptyMandatoryCategories(true)).as("prod refuses an empty mandatory list").isFalse();
        assertThat(properties.effectiveAllowEmptyMandatoryCategories(false)).isTrue();
        assertThat(new AuditUserActivityProperties().effectivePurgeWithoutArchive(true)).isFalse();
    }

    @Test
    void emptyVariablesLeaveTheProfileDefaultsInForce() {
        AuditUserActivityProperties properties = bind(environment(Map.of(
                "USER_AUDIT_PURGE_WITHOUT_ARCHIVE", "",
                "USER_AUDIT_ALLOW_EMPTY_MANDATORY_CATEGORIES", "")));

        assertThat(properties.getPurgeWithoutArchive()).isNull();
        assertThat(properties.getAllowEmptyMandatoryCategories()).isNull();
        assertThat(properties.effectivePurgeWithoutArchive(true)).isFalse();
        assertThat(properties.effectiveAllowEmptyMandatoryCategories(true)).isFalse();
    }

    @Test
    void explicitVariablesOverrideTheProfileDefaultInBothDirections() {
        AuditUserActivityProperties allowed = bind(environment(Map.of(
                "USER_AUDIT_PURGE_WITHOUT_ARCHIVE", "true",
                "USER_AUDIT_ALLOW_EMPTY_MANDATORY_CATEGORIES", "true")));

        assertThat(allowed.effectivePurgeWithoutArchive(true)).isTrue();
        assertThat(allowed.effectiveAllowEmptyMandatoryCategories(true)).isTrue();

        AuditUserActivityProperties forbidden = bind(environment(Map.of(
                "USER_AUDIT_PURGE_WITHOUT_ARCHIVE", "false",
                "USER_AUDIT_ALLOW_EMPTY_MANDATORY_CATEGORIES", "false")));

        assertThat(forbidden.effectivePurgeWithoutArchive(false)).isFalse();
        assertThat(forbidden.effectiveAllowEmptyMandatoryCategories(false)).isFalse();
    }

    @Test
    void environmentVariableUsedInComposeAndDocsIsRead() {
        AuditUserActivityProperties properties = bind(environment(VARIABLE, "172.16.0.0/12, 10.0.0.1"));

        assertThat(properties.getTrustedProxies()).containsExactly("172.16.0.0/12", "10.0.0.1");
    }

    @Test
    void emptyEnvironmentVariableDisablesTrust() {
        AuditUserActivityProperties properties = bind(environment(VARIABLE, ""));

        assertThat(properties.getTrustedProxies()).isEmpty();
    }

    @Test
    void explicitPropertyOverridesTheVariable() {
        AuditUserActivityProperties properties = bind(environment(VARIABLE, "172.16.0.0/12"),
                new MapPropertySource("cli", Map.of(
                        "user-audit.trusted-proxies", "10.0.0.0/8")));

        assertThat(properties.getTrustedProxies()).containsExactly("10.0.0.0/8");
    }

    @Test
    void storageAdaptersAreOffByDefault() {
        AuditUserActivityProperties properties = bind();

        assertThat(properties.getSink()).isEqualTo(AuditUserActivityProperties.Sink.JDBC);
        assertThat(properties.getBatchMaxSize()).isEqualTo(500);
        assertThat(properties.getKafka().getTopic()).isEqualTo("user-activity-events");
        assertThat(kafka().getConsumer().getGroupId()).isNull();
    }

    /** Переменные приёмника, как их передаёт compose: топик — собственный ключ журнала, группа — стандартный ключ Spring Kafka. */
    @Test
    void storageVariablesUsedInDeployAndDocsAreRead() {
        AuditUserActivityProperties properties = bind(environment(Map.of(
                "USER_AUDIT_SINK", "kafka",
                "USER_AUDIT_KAFKA_TOPIC", "audit-events")));

        assertThat(properties.getSink()).isEqualTo(AuditUserActivityProperties.Sink.KAFKA);
        assertThat(properties.getKafka().getTopic()).isEqualTo("audit-events");
        assertThat(kafka(environment(Map.of("USER_AUDIT_KAFKA_CONSUMER_GROUP_ID", "audit-service")))
                .getConsumer().getGroupId()).isEqualTo("audit-service");
    }

    /** Каталог состояния доставки — из переменной окружения; без него — тот же каталог, что был задан в файле. */
    @Test
    void deliveryStateDirectoryIsReadFromTheVariableAndCanBeSwitchedOff() {
        assertThat(bind().getStateDir()).isEqualTo(System.getProperty("java.io.tmpdir") + "/hgsdlc-user-activity");
        assertThat(bind(environment("USER_AUDIT_STATE_DIR", "/var/lib/hgsdlc/audit-state")).getStateDir())
                .isEqualTo("/var/lib/hgsdlc/audit-state");
        // пустая переменная — без метки: некорректная остановка остаётся без отчёта
        assertThat(bind(environment("USER_AUDIT_STATE_DIR", "")).getStateDir()).isEmpty();
    }

    @Test
    void blankSourceNodeFallsBackToTheHostNameOfTheNode() {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();

        properties.setSourceNode("node-1");
        assertThat(properties.getSourceNode()).isEqualTo("node-1");
        // пустое значение из окружения не должно превращать все узлы в один «localhost»
        properties.setSourceNode("  ");
        assertThat(properties.getSourceNode()).isNotBlank().isEqualTo(new AuditUserActivityProperties().getSourceNode());
        properties.setSourceNode(null);
        assertThat(properties.getSourceNode()).isNotBlank();
    }

    /** Каждая переменная — одна и без файла: доходит до своего свойства. */
    static Stream<Arguments> journalVariables() {
        return Stream.of(
                variable("USER_AUDIT_SINK", "kafka",
                        p -> assertThat(p.getSink()).isEqualTo(AuditUserActivityProperties.Sink.KAFKA)),
                variable("USER_AUDIT_KAFKA_TOPIC", "audit-events",
                        p -> assertThat(p.getKafka().getTopic()).isEqualTo("audit-events")),
                variable("USER_AUDIT_SOURCE_NODE", "backend-2",
                        p -> assertThat(p.getSourceNode()).isEqualTo("backend-2")),
                variable("USER_AUDIT_TRUSTED_PROXIES", "172.16.0.0/12, 10.0.0.1",
                        p -> assertThat(p.getTrustedProxies()).containsExactly("172.16.0.0/12", "10.0.0.1")),
                variable("USER_AUDIT_MANDATORY_CATEGORIES", "user-view,auth",
                        p -> assertThat(p.isMandatory(ActivityCategory.USER_VIEW) && p.isMandatory(ActivityCategory.AUTH)
                                && !p.isMandatory(ActivityCategory.ADMIN)).isTrue()),
                variable("USER_AUDIT_MIN_RETENTION_DAYS", "180",
                        p -> assertThat(p.retentionFloorDays(90)).isEqualTo(180)),
                variable("USER_AUDIT_ALLOW_EMPTY_MANDATORY_CATEGORIES", "true",
                        p -> assertThat(p.effectiveAllowEmptyMandatoryCategories(true)).isTrue()),
                variable("USER_AUDIT_ARCHIVE_DIR", "/var/lib/hgsdlc/audit-archive",
                        p -> assertThat(p.getArchiveDir()).isEqualTo("/var/lib/hgsdlc/audit-archive")),
                variable("USER_AUDIT_PURGE_WITHOUT_ARCHIVE", "true",
                        p -> assertThat(p.effectivePurgeWithoutArchive(true)).isTrue()),
                variable("USER_AUDIT_STATE_DIR", "/var/lib/hgsdlc/audit-state",
                        p -> assertThat(p.getStateDir()).isEqualTo("/var/lib/hgsdlc/audit-state")),
                variable("USER_AUDIT_STORAGE_MAX_ROWS", "50000000",
                        p -> assertThat(p.getStorageMaxRows()).isEqualTo(50_000_000L)),
                variable("USER_AUDIT_STORAGE_WARN_PERCENT", "70",
                        p -> assertThat(p.getStorageWarnPercent()).isEqualTo(70)),
                variable("USER_AUDIT_STORAGE_FORCE_PERCENT", "90",
                        p -> assertThat(p.getStorageForcePercent()).isEqualTo(90)),
                variable("USER_AUDIT_QUEUE_CAPACITY", "20000",
                        p -> assertThat(p.getQueueCapacity()).isEqualTo(20_000)),
                variable("USER_AUDIT_BATCH_MAX_SIZE", "250",
                        p -> assertThat(p.getBatchMaxSize()).isEqualTo(250)),
                variable("USER_AUDIT_API_KEY_COALESCE_SECONDS", "30",
                        p -> assertThat(p.getApiKeyCoalesceSeconds()).isEqualTo(30)),
                variable("USER_AUDIT_JOB_LEASE_SECONDS", "300",
                        p -> assertThat(p.getJobLeaseSeconds()).isEqualTo(300)),
                variable("USER_AUDIT_SHUTDOWN_FLUSH_MILLIS", "5000",
                        p -> assertThat(p.getShutdownFlushMillis()).isEqualTo(5_000L)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("journalVariables")
    void journalVariableIsReadWithoutTheApplicationFile(String name, String value,
            Consumer<AuditUserActivityProperties> expectation) {
        expectation.accept(bind(environment(name, value)));
    }

    /** Compose передаёт эти переменные пустыми, когда они не заданы: пустая переменная — то же, что дефолт. */
    static Stream<Arguments> emptyJournalVariables() {
        return Stream.of(
                variable("USER_AUDIT_SOURCE_NODE", "",
                        p -> assertThat(p.getSourceNode()).isEqualTo(new AuditUserActivityProperties().getSourceNode())),
                variable("USER_AUDIT_ARCHIVE_DIR", "",
                        p -> assertThat(p.getArchiveDir()).isEmpty()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("emptyJournalVariables")
    void emptyJournalVariableKeepsTheDefault(String name, String value,
            Consumer<AuditUserActivityProperties> expectation) {
        expectation.accept(bind(environment(name, value)));
    }

    /** Расписание очистки читает планировщик — из той же переменной, без моста в файле. */
    @Test
    void jobSchedulesAreReadFromTheVariablesWithoutTheApplicationFile() {
        assertThat(contextEnvironment().resolveRequiredPlaceholders(SchedulerTimingDefaults.USER_ACTIVITY_CLEANUP))
                .isEqualTo("0 17 3 * * *");

        ConfigurableEnvironment configured = contextEnvironment(environment(Map.of(
                "USER_AUDIT_CLEANUP_CRON", "0 5 4 * * *")));
        assertThat(configured.resolveRequiredPlaceholders(SchedulerTimingDefaults.USER_ACTIVITY_CLEANUP))
                .isEqualTo("0 5 4 * * *");
    }

    /** Условия и бины адаптеров хранилища читают те же переменные — без файла одна переменная включает Kafka. */
    @Test
    void sinkVariableAloneSwitchesTheWritingAdapterToKafka() {
        storeAdapters(Map.of("USER_AUDIT_SINK", "kafka")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(UserActivityEventSink.class);
            assertThat(context.getBean(UserActivityEventSink.class)).isInstanceOf(KafkaUserActivitySink.class);
            assertThat(context).doesNotHaveBean(JdbcUserActivityStore.class);
            assertThat(context).doesNotHaveBean(UserActivityKafkaConsumer.class);
        });
    }

    /** Читатель топика — отдельный процесс: топик, группу и адрес кластера он берёт из тех же ключей user-audit.*. */
    @Test
    void readerConfigurationTakesTheTopicAndTheGroupFromTheVariables() {
        new ApplicationContextRunner()
                .withPropertyValues("user-audit.kafka.bootstrap-servers=localhost:19092",
                        "user-audit.kafka.listener.auto-startup=false")
                .withInitializer(context -> context.getEnvironment().getPropertySources()
                        .addFirst(environment(Map.of("USER_AUDIT_KAFKA_TOPIC", "audit-events",
                                "USER_AUDIT_KAFKA_CONSUMER_GROUP_ID", "audit-service"))))
                .withBean(AuditStore.class, () -> auditStore)
                .withBean(com.fasterxml.jackson.databind.ObjectMapper.class)
                .withUserConfiguration(BoundProperties.class, UserActivityKafkaConsumerConfig.class).run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("userActivityKafkaConsumer");
                    assertThat(context).hasBean("journalConsumerStore");
                    assertThat(context).doesNotHaveBean(KafkaUserActivitySink.class);
                    assertThat(context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainers())
                            .singleElement()
                            .satisfies(container -> assertThat(container.getContainerProperties().getTopics())
                                    .containsExactly("audit-events"));
                    // группа читателя — из стандартного ключа consumer.group-id, без моста и без выражения в аннотации
                    assertThat(context.getBean("userActivityListenerContainerFactory", ConcurrentKafkaListenerContainerFactory.class)
                            .getConsumerFactory().getConfigurationProperties())
                            .containsEntry(ConsumerConfig.GROUP_ID_CONFIG, "audit-service")
                            .containsEntry(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, List.of("localhost:19092"));
                });
    }

    /** Стандартные ключи Spring Kafka ({@code user-audit.kafka.*}) читаются из переменных без файла — каждый сам. */
    static Stream<Arguments> kafkaVariables() {
        return Stream.of(
                kafkaVariable("USER_AUDIT_KAFKA_BOOTSTRAP_SERVERS", "kafka-1:9092,kafka-2:9092",
                        k -> assertThat(k.getBootstrapServers()).containsExactly("kafka-1:9092", "kafka-2:9092")),
                kafkaVariable("USER_AUDIT_KAFKA_CONSUMER_GROUP_ID", "audit-service",
                        k -> assertThat(k.getConsumer().getGroupId()).isEqualTo("audit-service")),
                kafkaVariable("USER_AUDIT_KAFKA_CONSUMER_AUTO_OFFSET_RESET", "latest",
                        k -> assertThat(k.getConsumer().getAutoOffsetReset()).isEqualTo("latest")),
                kafkaVariable("USER_AUDIT_KAFKA_CONSUMER_ENABLE_AUTO_COMMIT", "true",
                        k -> assertThat(k.getConsumer().getEnableAutoCommit()).isTrue()),
                kafkaVariable("USER_AUDIT_KAFKA_CONSUMER_MAX_POLL_RECORDS", "50",
                        k -> assertThat(k.getConsumer().getMaxPollRecords()).isEqualTo(50)),
                kafkaVariable("USER_AUDIT_KAFKA_CONSUMER_CLIENT_ID", "journal",
                        k -> assertThat(k.getConsumer().getClientId()).isEqualTo("journal")),
                // записи карт *.properties.* доходит только каноническое имя (дефисы пути убраны)
                kafkaVariable("USERAUDIT_KAFKA_CONSUMER_PROPERTIES_MAX_POLL_INTERVAL_MS", "60000",
                        k -> assertThat(k.getConsumer().getProperties()).containsEntry("max.poll.interval.ms", "60000")),
                kafkaVariable("USER_AUDIT_KAFKA_PRODUCER_ACKS", "1",
                        k -> assertThat(k.getProducer().getAcks()).isEqualTo("1")),
                kafkaVariable("USER_AUDIT_KAFKA_PRODUCER_RETRIES", "2",
                        k -> assertThat(k.getProducer().getRetries()).isEqualTo(2)),
                kafkaVariable("USERAUDIT_KAFKA_PRODUCER_PROPERTIES_ENABLE_IDEMPOTENCE", "false",
                        k -> assertThat(k.getProducer().getProperties()).containsEntry("enable.idempotence", "false")),
                kafkaVariable("USER_AUDIT_KAFKA_SECURITY_PROTOCOL", "SSL",
                        k -> assertThat(k.getSecurity().getProtocol()).isEqualTo("SSL")),
                kafkaVariable("USER_AUDIT_KAFKA_SSL_PROTOCOL", "TLS",
                        k -> assertThat(k.getSsl().getProtocol()).isEqualTo("TLS")),
                kafkaVariable("USER_AUDIT_KAFKA_LISTENER_AUTO_STARTUP", "false",
                        k -> assertThat(k.getListener().isAutoStartup()).isFalse()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kafkaVariables")
    void kafkaNativeVariableIsReadWithoutTheApplicationFile(String name, String value,
            Consumer<KafkaProperties> expectation) {
        expectation.accept(kafka(environment(name, value)));
    }

    /**
     * Имена переменной группы, которые Spring Boot принимает: как у остальных ключей журнала (дефис заменён
     * подчёркиванием — {@code USER_AUDIT_*}) и каноническое (дефис убран). Смешанные формы не доходят.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"USER_AUDIT_KAFKA_CONSUMER_GROUP_ID", "USERAUDIT_KAFKA_CONSUMER_GROUPID"})
    void kafkaGroupIdVariableIsReadInBothSpellings(String name) {
        assertThat(kafka(environment(name, "audit-service")).getConsumer().getGroupId()).isEqualTo("audit-service");
    }

    /** Без переменных блок Kafka журнала — умолчания Spring Kafka: группу и смещение читателя задаёт код адаптера. */
    @Test
    void kafkaBlockWithoutVariablesKeepsTheSpringKafkaDefaults() {
        assertThat(kafka()).usingRecursiveComparison().isEqualTo(new KafkaProperties());
    }

    /** Адрес кластера: свой ключ журнала; если он пуст — spring.kafka.bootstrap-servers существующих поставок. */
    @Test
    void bootstrapServersFallBackToSpringKafka() {
        assertThat(UserAuditKafka.properties(contextEnvironment(
                environment(Map.of("SPRING_KAFKA_BOOTSTRAP_SERVERS", "env-1:9092")))).getBootstrapServers())
                .containsExactly("env-1:9092");
        assertThat(UserAuditKafka.properties(contextEnvironment(new MapPropertySource("cli",
                Map.of("spring.kafka.bootstrap-servers", "spring-1:9092,spring-2:9092")))).getBootstrapServers())
                .containsExactly("spring-1:9092", "spring-2:9092");
        ConfigurableEnvironment both = contextEnvironment(
                environment(Map.of("USER_AUDIT_KAFKA_BOOTSTRAP_SERVERS", "journal-1:9092")));
        both.getPropertySources().addLast(new MapPropertySource("cli", Map.of("spring.kafka.bootstrap-servers", "spring-1:9092")));
        assertThat(UserAuditKafka.properties(both).getBootstrapServers()).containsExactly("journal-1:9092");
        // пустой адрес журнала — то же, что не заданный
        ConfigurableEnvironment blank = contextEnvironment(environment(Map.of("USER_AUDIT_KAFKA_BOOTSTRAP_SERVERS", "")));
        blank.getPropertySources().addLast(new MapPropertySource("cli", Map.of("spring.kafka.bootstrap-servers", "spring-1:9092")));
        assertThat(UserAuditKafka.properties(blank).getBootstrapServers()).containsExactly("spring-1:9092");
        // нигде не задан — умолчание Spring Kafka, то же, что было у площадки
        assertThat(UserAuditKafka.properties(contextEnvironment()).getBootstrapServers())
                .isEqualTo(new KafkaProperties().getBootstrapServers());
    }

    /** Каждый ключ базы журнала ({@code user-audit.store.*}) читается из своей переменной USER_AUDIT_DB_*. */
    static Stream<Arguments> storeVariables() {
        return Stream.of(
                storeVariable("USER_AUDIT_DB_URL", "jdbc:postgresql://audit:5432/journal", AuditStoreProperties::getUrl),
                storeVariable("USER_AUDIT_DB_USERNAME", "journal", AuditStoreProperties::getUsername),
                storeVariable("USER_AUDIT_DB_PASSWORD", "secret", AuditStoreProperties::getPassword),
                storeVariable("USER_AUDIT_DB_DRIVER_CLASS_NAME", "org.postgresql.Driver", AuditStoreProperties::getDriverClassName),
                storeVariable("USER_AUDIT_DB_MAINTENANCE_URL", "jdbc:postgresql://audit:5432/journal?role=purge",
                        AuditStoreProperties::getMaintenanceUrl),
                storeVariable("USER_AUDIT_DB_MAINTENANCE_USERNAME", "purger", AuditStoreProperties::getMaintenanceUsername),
                storeVariable("USER_AUDIT_DB_MAINTENANCE_PASSWORD", "secret", AuditStoreProperties::getMaintenancePassword),
                storeVariable("USER_AUDIT_DB_POOL_MAX_SIZE", "12", p -> p.getMaximumPoolSize()),
                storeVariable("USER_AUDIT_DB_CONNECTION_TIMEOUT_MS", "1500", p -> p.getConnectionTimeoutMillis()),
                storeVariable("USER_AUDIT_DB_QUERY_TIMEOUT_MS", "2500", p -> p.getQueryTimeoutMillis()),
                storeVariable("USER_AUDIT_DB_READ_TIMEOUT_MS", "15000", p -> p.getReadTimeoutMillis()),
                storeVariable("USER_AUDIT_DB_MAINTENANCE_TIMEOUT_MS", "30000", p -> p.getMaintenanceTimeoutMillis()));
    }

    /**
     * Каждый ключ базы журнала читается из своей переменной на площадке — через мосты application.yml.
     * Отдельный процесс читателя получает те же мосты (JournalConsumerApplication): без файла это только
     * переменные подключения.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("storeVariables")
    void storeVariableIsReadOnThePlatformAndInTheReader(String name, String value,
            Function<AuditStoreProperties, Object> getter) throws IOException {
        Object fallback = getter.apply(new AuditStoreProperties());

        assertThat(getter.apply(bindStore(applicationFile(contextEnvironment(environment(name, value))))))
                .as(name + " on the platform").isNotEqualTo(fallback);
        ConfigurableEnvironment reader = contextEnvironment(environment(name, value));
        Map<String, Object> bridges = new LinkedHashMap<>();
        for (String bridge : JournalConsumerApplication.STORE_BRIDGES) {
            String[] pair = bridge.split("=", 2);
            bridges.put(pair[0], pair[1]);
        }
        reader.getPropertySources().addLast(new MapPropertySource("reader", bridges));
        boolean bridged = bridges.values().stream().anyMatch(placeholder -> placeholder.toString().contains("{" + name + ":"));
        assertThat(java.util.Objects.equals(getter.apply(bindStore(reader)), fallback))
                .as(name + " in the reader: " + (bridged ? "bridged" : "not bridged, class default")).isEqualTo(!bridged);
        // сама по себе переменная ключом не становится: имя USER_AUDIT_DB_* не выводится из user-audit.store.*
        assertThat(java.util.Objects.equals(getter.apply(bindStore(contextEnvironment(environment(name, value)))), fallback)).isTrue();
    }

    /** Записи карты — второе место, где нужны имена из файла: без них переменная доходит только до файла. */
    @Test
    void categorySwitchNeedsTheKeysOfTheApplicationFile() {
        // без записей events.* в файле байндер не видит ключа карты, и переменная не применяется
        assertThat(bind(environment("USER_AUDIT_EVENTS_USER_VIEW_ENABLED", "false"))
                .defaultsFor(ActivityCategory.USER_VIEW).isEnabled()).isTrue();
    }

    /** То, что остаётся в файле, не задаёт ничего своего: с файлом и без файла свойства одинаковы. */
    @Test
    void whatStaysInTheApplicationFileChangesNoDefault() throws IOException {
        assertThat(bindWithApplicationFile()).usingRecursiveComparison().isEqualTo(bind());
    }

    /** Настройки журнала привязаны к окружению контекста — как в приложении. */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AuditUserActivityProperties.class)
    static class BoundProperties {
    }

    /** Контекст адаптеров хранилища без application.yml; переменные окружения поданы источником с именем приложения. */
    private static ApplicationContextRunner storeAdapters(Map<String, Object> variables) {
        return new ApplicationContextRunner()
                .withPropertyValues("user-audit.kafka.bootstrap-servers=localhost:19092",
                        "user-audit.kafka.listener.auto-startup=false")
                .withInitializer(context -> context.getEnvironment().getPropertySources()
                        .addFirst(environment(variables)))
                .withBean(AuditStore.class, () -> auditStore)
                .withUserConfiguration(BoundProperties.class, UserActivityStoreConfig.class);
    }

    private static Arguments variable(String name, String value, Consumer<AuditUserActivityProperties> expectation) {
        return Arguments.of(name, value, expectation);
    }

    /**
     * Источник переменных окружения с именем, оканчивающимся на {@code systemEnvironment} — как у настоящего:
     * по нему байндер узнаёт, что имена в источнике надо сопоставлять с ключами
     * ({@code USER_AUDIT_SINK} → {@code user-audit.sink}).
     */
    private static SystemEnvironmentPropertySource environment(String name, String value) {
        return environment(Map.of(name, value));
    }

    private static SystemEnvironmentPropertySource environment(Map<String, Object> variables) {
        return new SystemEnvironmentPropertySource("test-" + StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                variables);
    }

    /** Без application.yml и источников самого JVM: только поданные значения — как контекст без файла. */
    private static AuditUserActivityProperties bind(PropertySource<?>... overrides) {
        return Binder.get(contextEnvironment(overrides)).bindOrCreate("user-audit", TARGET);
    }

    /** Только application.yml и поданные поверх него значения — так выглядит контекст с файлом. */
    private static AuditUserActivityProperties bindWithApplicationFile(PropertySource<?>... overrides) throws IOException {
        return Binder.get(applicationFile(contextEnvironment(overrides))).bindOrCreate("user-audit", TARGET);
    }

    private static KafkaProperties kafka() {
        return UserAuditKafka.properties(contextEnvironment());
    }

    /** Стандартные ключи Spring Kafka журнала — тот же экземпляр, что получает адаптер (UserAuditKafka). */
    private static KafkaProperties kafka(PropertySource<?>... overrides) {
        return UserAuditKafka.properties(contextEnvironment(overrides));
    }

    private static AuditStoreProperties bindStore(ConfigurableEnvironment environment) {
        return Binder.get(environment).bindOrCreate("user-audit.store", Bindable.of(AuditStoreProperties.class));
    }

    private static ConfigurableEnvironment applicationFile(ConfigurableEnvironment environment) throws IOException {
        for (PropertySource<?> source : new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))) {
            environment.getPropertySources().addLast(source);
        }
        return environment;
    }

    private static Arguments kafkaVariable(String name, String value, Consumer<KafkaProperties> expectation) {
        return Arguments.of(name, value, expectation);
    }

    private static Arguments storeVariable(String name, String value, Function<AuditStoreProperties, Object> getter) {
        return Arguments.of(name, value, getter);
    }

    private static ConfigurableEnvironment contextEnvironment(PropertySource<?>... overrides) {
        ConfigurableEnvironment environment = new StandardEnvironment() {
            @Override
            protected void customizePropertySources(MutablePropertySources propertySources) {
            }
        };
        for (PropertySource<?> override : overrides) {
            environment.getPropertySources().addFirst(override);
        }
        return environment;
    }
}
