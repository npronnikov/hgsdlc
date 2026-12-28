package ru.hgd.sdlc.application.useractivity.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.utility.DockerImageName;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.adapters.kafka.UserActivityKafkaConsumer;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.bootstrap.JournalConsumerApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Эквивалентность двух путей события в журнал на настоящих PostgreSQL и Kafka: одно и то же событие —
 * в том виде, в каком его готовит запись по HTTP, — записывается через JDBC в первую базу и через
 * топик и отдельный процесс читателя ({@link JournalConsumerApplication}) — во вторую. Строки должны
 * совпадать во всех содержательных полях: читатель не прибавляет к событию ничего от себя. Локальный
 * номер строки и момент записи базой не сравниваются, JSON сравнивается по структуре.
 */
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class UserActivityKafkaJdbcEquivalenceTest {

    private static final String DIRECT_DATABASE = "audit_direct";
    private static final String KAFKA_DATABASE = "audit_via_kafka";
    private static final String TOPIC = "user-activity-events-equivalence";
    private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");
    /** Локальные для базы: номер строки из её последовательности и момент записи её часами. */
    private static final Set<String> LOCAL_COLUMNS = Set.of("seq", "stored_at");
    /**
     * Читатель — процесс без Actuator: группа здоровья площадки из application.yml называет индикатор базы,
     * которого в его контексте нет; аргумент командной строки перекрывает её для этого теста.
     */
    private static final String READINESS_OVERRIDE =
            "--management.endpoint.health.group.readiness.include=readinessState";
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final ActivityDetailsSanitizer SANITIZER = new DefaultActivityDetailsSanitizer(new ObjectMapper());

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final ConfluentKafkaContainer KAFKA = new ConfluentKafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

    private static ConfigurableApplicationContext reader;
    private static JdbcUserActivityStore direct;
    private static KafkaUserActivitySink sink;
    private static JdbcTemplate directJdbc;
    private static JdbcTemplate kafkaJdbc;

    @BeforeAll
    static void start() {
        try (var admin = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + DIRECT_DATABASE);
            statement.execute("CREATE DATABASE " + KAFKA_DATABASE);
        } catch (Exception failure) {
            throw new IllegalStateException("Could not create the two journal databases", failure);
        }
        // путь площадки без топика: то же событие, тот же changelog журнала, тот же адаптер записи — в первой базе
        DataSource platformSide = new DriverManagerDataSource(url(DIRECT_DATABASE), POSTGRES.getUsername(), POSTGRES.getPassword());
        WorkerSchemaTestDatabase.migrateAudit(platformSide);
        direct = new JdbcUserActivityStore(new JdbcTemplate(platformSide), new DataSourceTransactionManager(platformSide));
        directJdbc = jdbc(DIRECT_DATABASE);
        // отдельный процесс читателя, как его собирает journalConsumerJar: свои переменные базы журнала
        reader = new SpringApplicationBuilder(JournalConsumerApplication.class).web(WebApplicationType.NONE)
                .properties(JournalConsumerApplication.STORE_BRIDGES)
                .properties("spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                        "USER_AUDIT_DB_URL=" + url(KAFKA_DATABASE),
                        "USER_AUDIT_DB_USERNAME=" + POSTGRES.getUsername(),
                        "USER_AUDIT_DB_PASSWORD=" + POSTGRES.getPassword(),
                        "user-audit.kafka.topic=" + TOPIC,
                        "user-audit.store.query-timeout-millis=1000")
                .run(READINESS_OVERRIDE);
        kafkaJdbc = jdbc(KAFKA_DATABASE);
        sink = new KafkaUserActivitySink(new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(producerConfig())), TOPIC);
    }

    @AfterAll
    static void stop() {
        if (reader != null) {
            reader.close();
        }
    }

    @Test
    @Order(1)
    void theSameEventIsStoredIdenticallyThroughJdbcAndThroughKafka() throws Exception {
        List<UserActivityEvent> events = new ArrayList<>();
        // длинный текст: усечение по колонкам
        events.add(event(record(UserActivityType.USER_MUTATION, "project.update").userId("u".repeat(300))
                .displayName("D".repeat(300)).entityType("e".repeat(100)).entityId("i".repeat(300))
                .entityTitle("T".repeat(400)).action("a".repeat(200)).errorCode("c".repeat(200))
                .onBehalfOf("b".repeat(300)),
                new ActivityRequestContext("1".repeat(100), "A".repeat(700), "M".repeat(20),
                        "/api/projects/" + "p".repeat(600) + "?token=abcdefgh12345678", "r".repeat(100), 200,
                        "s".repeat(100), "m".repeat(40))));
        // уже замаскированные поля
        events.add(event(record(UserActivityType.USER_MUTATION, "project.update").entityTitle("Token [redacted]"),
                new ActivityRequestContext("203.0.113.42", "JUnit/1", "POST", "/api/tokens?[redacted]", "req-masked", 200)));
        // разные способы входа
        events.add(event(record(UserActivityType.LOGIN, "auth.login").entityType("auth_session").entityId("s-1"),
                new ActivityRequestContext("10.0.0.1", "Mozilla/5.0", "POST", "/api/auth/login", "req-1", 200,
                        "s-1", "session")));
        // вход по токену внешнего поставщика: способ входа называет точка захвата, а не запрос сессии
        events.add(event(record(UserActivityType.LOGIN, "auth.login").authMethod("oidc")
                .entityType("auth_session").entityId("7f3c9a1b-2c4d-4e5f-8a69-0b1c2d3e4f50"),
                new ActivityRequestContext("10.0.0.1", "Mozilla/5.0", "GET", "/api/auth/oidc/callback", "req-oidc", 200,
                        "s-1", "session")));
        events.add(event(record(UserActivityType.LOGOUT, "auth.logout").entityType("auth_session").entityId("s-1"),
                new ActivityRequestContext("10.0.0.2", "Mozilla/5.0", "POST", "/api/auth/logout", "req-2", 204,
                        "s-1", "session")));
        events.add(event(record(UserActivityType.API_KEY_USED, "api-key-used")
                        .onBehalfOf("api_key:ci-" + "k".repeat(40)),
                new ActivityRequestContext("10.0.0.3", "CI/1", "POST", "/api/external/v1/runs/launch", "req-3", 200,
                        "k-1", "api_key")));
        // системное событие
        events.add(event(record(UserActivityType.AUDIT_DELIVERY_FAILED, "audit.delivery_lost").userId("system"),
                new ActivityRequestContext("127.0.0.1", null, null, null, null, null)));
        // подробности с секретом, вложенным объектом и списком
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("password", "hunter2-secret-value");
        facts.put("attempt", 3);
        facts.put("nested", Map.of("token", "abcdefgh12345678", "list", List.of("x", 42)));
        events.add(event(record(UserActivityType.USER_MUTATION, "project.update").details(facts),
                new ActivityRequestContext("203.0.113.9", "JUnit/2", "PUT", "/api/projects/p-1", "req-4", 200)));
        // подробности, которые не уложились в предел: запись усекла их строками и составом — вторая маскировка
        // готового события не усекает их ещё раз
        Map<String, Object> oversized = new LinkedHashMap<>();
        oversized.put("password", "hunter2-secret-value");
        oversized.put("changes", IntStream.range(0, 60).mapToObj(i -> "v".repeat(900)).toList());
        for (int i = 0; i < 120; i++) {
            oversized.put("field_" + i, "v".repeat(900));
        }
        events.add(event(record(UserActivityType.USER_MUTATION, "project.update").details(oversized),
                new ActivityRequestContext("203.0.113.10", "JUnit/5", "PUT", "/api/projects/p-9", "req-7", 200)));
        // повторная доставка одного идентификатора: второй строки нет ни в одной базе
        events.add(events.get(0));

        for (UserActivityEvent event : events) {
            direct.append(List.of(event));
            sink.append(List.of(event));
        }

        Set<UUID> ids = events.stream().map(UserActivityEvent::id).collect(Collectors.toSet());
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(kafkaJdbc.queryForList("SELECT id FROM audit.user_activity_events", UUID.class))
                        .containsExactlyInAnyOrderElementsOf(ids));

        Map<UUID, Map<String, Object>> throughJdbc = rows(directJdbc);
        Map<UUID, Map<String, Object>> throughKafka = rows(kafkaJdbc);
        assertThat(throughJdbc.keySet()).isEqualTo(ids);
        for (UUID id : ids) {
            Map<String, Object> expected = throughJdbc.get(id);
            Map<String, Object> actual = throughKafka.get(id);
            assertThat(actual).as("event %s through Kafka", id).isNotNull();
            for (String column : expected.keySet()) {
                if (!LOCAL_COLUMNS.contains(column) && !"details_json".equals(column)) {
                    assertThat(actual.get(column)).as("event %s, column %s", id, column).isEqualTo(expected.get(column));
                }
            }
            // JSON сравнивается по структуре, а не по тексту
            assertThat(actual.get("details_json") == null ? null : JSON.readTree((String) actual.get("details_json")))
                    .as("event %s, details", id)
                    .isEqualTo(expected.get("details_json") == null ? null : JSON.readTree((String) expected.get("details_json")));
        }
        // обратный индекс ссылок — тот же: сущности, которые называют строки, у обеих баз совпадают
        assertThat(refs(kafkaJdbc)).isEqualTo(refs(directJdbc));
        assertThat(kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_quarantine", Long.class)).isZero();
    }

    /** Запись чужой версии схемы читатель не разбирает: она уходит в карантин, событий не касается. */
    @Test
    @Order(2)
    void recordOfAnUnsupportedSchemaVersionIsQuarantinedByTheReader() throws Exception {
        long eventsBefore = kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class);
        UserActivityEvent foreign = event(record(UserActivityType.USER_MUTATION, "project.update"),
                new ActivityRequestContext("203.0.113.4", "JUnit/3", "POST", "/api/projects/p-2", "req-5", 200));
        try (var producer = new KafkaProducer<String, String>(producerConfig())) {
            ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, "key", UserActivityEventJson.write(foreign));
            record.headers().add(new RecordHeader("x-schema-version", "99".getBytes(StandardCharsets.UTF_8)));
            producer.send(record).get(30, TimeUnit.SECONDS);
        }

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(kafkaJdbc.queryForList("SELECT reason FROM audit.user_activity_quarantine", String.class))
                        .containsExactly("schema_version_unsupported"));
        assertThat(kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class))
                .isEqualTo(eventsBefore);
        assertThat(kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events WHERE id = ?", Long.class,
                foreign.id())).isZero();
    }

    /**
     * Сбой базы читателя: таблицу ссылок держит чужая транзакция, и первая доставка батча падает на записи —
     * вставка ждёт блокировку до предела запроса и отменяется базой. Батч не подтверждается и читается снова:
     * после снятия блокировки событие оказывается в журнале ровно один раз, а в карантине ничего нового —
     * отказ базы не является отказом по содержимому.
     */
    @Test
    @Order(3)
    void eventIsStoredExactlyOnceAfterTheReadersStoreFails() throws Exception {
        long eventsBefore = kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class);
        long quarantineBefore = kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_quarantine", Long.class);
        UserActivityEvent event = event(record(UserActivityType.USER_MUTATION, "project.update")
                .entityType("project").entityId("p-3"),
                new ActivityRequestContext("203.0.113.5", "JUnit/4", "POST", "/api/projects/p-3", "req-6", 200));
        Logger consumerLog = (Logger) LoggerFactory.getLogger(UserActivityKafkaConsumer.class);
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        consumerLog.addAppender(lines);
        try (Connection blocker = DriverManager.getConnection(url(KAFKA_DATABASE), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            blocker.setAutoCommit(false);
            try (Statement statement = blocker.createStatement()) {
                statement.execute("LOCK TABLE audit.user_activity_event_refs IN ACCESS EXCLUSIVE MODE");
            }
            try {
                sink.append(List.of(event));
                await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(lines.list.stream()
                        .map(ILoggingEvent::getFormattedMessage).toList())
                        .as("the reader hit the failing store")
                        .anySatisfy(line -> assertThat(line).startsWith("user_activity_kafka_store_write_failed")));
            } finally {
                // блокировка снята: следующий прочтённый батч записывается
                blocker.rollback();
            }
        } finally {
            consumerLog.detachAppender(lines);
        }

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events WHERE id = ?",
                        Long.class, event.id())).isEqualTo(1L));
        assertThat(kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class))
                .isEqualTo(eventsBefore + 1);
        assertThat(kafkaJdbc.queryForObject("SELECT count(*) FROM audit.user_activity_quarantine", Long.class))
                .isEqualTo(quarantineBefore);
    }

    private static Map<UUID, Map<String, Object>> rows(JdbcTemplate jdbc) {
        Map<UUID, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT *, details_json::text AS details_text FROM audit.user_activity_events")) {
            row.put("details_json", row.remove("details_text"));
            rows.put((UUID) row.get("id"), row);
        }
        return rows;
    }

    /** Ссылки строк на сущности по идентификатору события: «тип:идентификатор». */
    private static Map<UUID, Set<String>> refs(JdbcTemplate jdbc) {
        Map<UUID, Set<String>> refs = new LinkedHashMap<>();
        jdbc.query("SELECT r.seq, r.entity_type, r.entity_id, e.id FROM audit.user_activity_event_refs r"
                + " JOIN audit.user_activity_events e ON e.seq = r.seq", row -> {
            refs.computeIfAbsent(row.getObject("id", UUID.class), ignored -> new TreeSet<>())
                    .add(row.getString("entity_type") + ":" + row.getString("entity_id"));
        });
        return refs;
    }

    /** Событие в том виде, в каком запись по HTTP отдаёт его писателю: фабрика события и контракт. */
    private static UserActivityEvent event(UserActivityRecord.UserActivityRecordBuilder record,
                                         ActivityRequestContext context) {
        return UserActivityEventMapper.toContract(UserActivityEventFactory.create(record.build(), context, SANITIZER, AT, "node-1"));
    }

    private static UserActivityRecord.UserActivityRecordBuilder record(UserActivityType type, String action) {
        return UserActivityRecord.builder().id(UUID.randomUUID()).type(type).action(action).userId("alice")
                .displayName("Alice").result(ActivityResult.SUCCESS);
    }

    private static JdbcTemplate jdbc(String database) {
        return new JdbcTemplate(new DriverManagerDataSource(url(database), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private static String url(String database) {
        return POSTGRES.getJdbcUrl().replaceFirst("^(jdbc:postgresql://[^/]+/)[^?]+", "$1" + database);
    }

    private static Map<String, Object> producerConfig() {
        return Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    }
}
