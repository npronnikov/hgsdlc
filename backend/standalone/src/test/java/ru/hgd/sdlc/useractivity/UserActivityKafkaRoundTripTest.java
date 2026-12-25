package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.NestedTestConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.JournalConsumerApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Путь событий на настоящем брокере: площадка пишет их в топик адаптером записи, а читает отдельный
 * процесс аудита (JournalConsumerApplication) и кладёт в базу адаптером записи. Здесь он свёрнут
 * в один JVM, но в своём контексте — без входящего API.
 */
@Testcontainers(disabledWithoutDocker = true)
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "user-audit.sink=kafka",
        "user-audit.kafka.topic=user-activity-events-roundtrip"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivityKafkaRoundTripTest {

    private static final String TOPIC = "user-activity-events-roundtrip";
    private static final String LOGIN_BODY = "{\"username\":\"%s\",\"password\":\"%s\"}";
    private static final String MARKER_ACTION = "roundtrip.marker";

    @Container
    static final ConfluentKafkaContainer KAFKA = new ConfluentKafkaContainer(
            DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

    @DynamicPropertySource
    static void broker(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityEventSink sink;
    @Autowired
    private Environment environment;

    /**
     * Читатель топика — тот же отдельный процесс, что собирает journalConsumerJar, в контексте этого теста.
     * Процесс без Actuator: группа здоровья площадки из application.yml называет индикатор базы, которого
     * в его контексте нет; аргумент командной строки перекрывает её.
     */
    private static volatile ConfigurableApplicationContext reader;
    private static final String READINESS_OVERRIDE =
            "--management.endpoint.health.group.readiness.include=readinessState";

    @AfterAll
    static void stopReader() {
        if (reader != null) {
            reader.close();
        }
    }

    private void reader() {
        if (reader == null) {
            synchronized (UserActivityKafkaRoundTripTest.class) {
                if (reader == null) {
                    reader = new SpringApplicationBuilder(JournalConsumerApplication.class)
                            .web(WebApplicationType.NONE)
                            .properties("spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                                    "USER_AUDIT_DB_URL=" + environment.getProperty("spring.datasource.url"),
                                    "USER_AUDIT_DB_USERNAME=" + Objects.requireNonNullElse(environment.getProperty("spring.datasource.username"), ""),
                                    "USER_AUDIT_DB_PASSWORD=" + Objects.requireNonNullElse(environment.getProperty("spring.datasource.password"), ""),
                                    "user-audit.kafka.topic=" + TOPIC)
                            .run(READINESS_OVERRIDE);
                }
            }
        }
    }

    /** Токен сеанса из ответа успешного входа. */
    private String token(ResultActions signedIn) throws Exception {
        return objectMapper.readTree(signedIn.andReturn().getResponse().getContentAsString())
                .path("data").path("token").asText();
    }

    /** Запись, как её кладёт в топик адаптер записи: с заголовком версии схемы. */
    private static ProducerRecord<String, String> versioned(String key, String value) {
        ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, key, value);
        record.headers().add("x-schema-version", Integer.toString(UserActivityEvent.SCHEMA_VERSION).getBytes(StandardCharsets.UTF_8));
        return record;
    }

    @Test
    void platformEventsTravelThroughKafkaIntoTheDatabaseAndRedeliveryAddsNothing() throws Exception {
        assertThat(sink).isInstanceOf(KafkaUserActivitySink.class);
        reader();

        // неудачный вход пишется в Kafka синхронно, успешный — после коммита сессии
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", "JUnit/1")
                        .content(LOGIN_BODY.formatted("nobody-" + UUID.randomUUID(), "wrong-password")))
                .andExpect(status().isUnauthorized());
        String admin = token(mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("User-Agent", "JUnit/1")
                .content(LOGIN_BODY.formatted("admin", "admin"))).andExpect(status().isOk()));

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(userIdsOf("SELECT user_id FROM audit.user_activity_events WHERE event_type IN ('LOGIN', 'LOGIN_FAILED')"))
                        .hasSize(2));
        Map<String, Object> login = jdbcTemplate.queryForMap(
                "SELECT user_id, action, result, ip, user_agent, http_path, on_behalf_of, details_json FROM audit.user_activity_events "
                        + "WHERE event_type = 'LOGIN'");
        assertThat(login.get("user_id")).isEqualTo("admin");
        assertThat(login.get("action")).isEqualTo("auth.login");
        assertThat(login.get("result")).isEqualTo("SUCCESS");
        assertThat(login.get("ip")).isEqualTo("127.0.0.1");
        assertThat(login.get("user_agent")).isEqualTo("JUnit/1");
        assertThat(login.get("http_path")).isEqualTo("/api/auth/login");
        // детали строки — те же, что у записи в базу минуя топик: область события
        assertThat((String) login.get("details_json")).contains("\"scope\":\"authentication\"");
        // неизвестное имя входа — свой код отказа, как у записи в базу минуя топик
        assertThat(jdbcTemplate.queryForObject(
                "SELECT error_code FROM audit.user_activity_events WHERE event_type = 'LOGIN_FAILED'", String.class))
                .isEqualTo("user_not_found");

        // повторная доставка того же сообщения: в топике две записи, в таблице одна строка
        String delivered = readMessageOf("auth.login", "SUCCESS");
        UUID marker = UUID.randomUUID();
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(producerProperties())) {
            producer.send(versioned("run", delivered)).get(30, TimeUnit.SECONDS);
            producer.send(versioned("run", UserActivityEventJson.write(markerEvent(marker)))).get(30, TimeUnit.SECONDS);
        }
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_events WHERE id = ?",
                        Long.class, marker)).isEqualTo(1L));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit.user_activity_events WHERE event_type IN ('LOGIN', 'LOGIN_FAILED')", Long.class))
                .isEqualTo(2L);
        // строка успешного входа записана читателем вместе со ссылкой на сессию (обратный индекс поиска)
        assertThat(jdbcTemplate.queryForList("SELECT r.entity_type || ':' || r.entity_id FROM audit.user_activity_event_refs r"
                + " JOIN audit.user_activity_events e ON e.seq = r.seq WHERE e.event_type = 'LOGIN'", String.class))
                .hasSize(1).first().asString().startsWith("auth_session:");

        // путь до карточки: строку, пришедшую через топик, площадка читает из таблицы API журнала
        long seq = jdbcTemplate.queryForObject("SELECT seq FROM audit.user_activity_events WHERE event_type = 'LOGIN'", Long.class);
        JsonNode card = objectMapper.readTree(mockMvc.perform(get("/api/user-activity/" + seq)
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        assertThat(card.path("action").asText()).isEqualTo("auth.login");
        assertThat(card.path("status_code").asInt()).isEqualTo(200);
    }

    /**
     * Та же цепочка с отдельной базой журнала ({@code USER_AUDIT_DB_URL}): площадка пишет в топик, читатель
     * кладёт в базу журнала — в базе платформы журнала нет вовсе, а карточку площадка читает из базы журнала.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @ContextConfiguration(initializers = StandaloneTestEnvironment.class)
    @SpringBootTest(classes = HgdSdlcApplication.class, properties = {
            "user-audit.sink=kafka",
            "user-audit.kafka.topic=user-activity-events-roundtrip-separate"})
    @AutoConfigureMockMvc
    @ActiveProfiles("test")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class JournalInASeparateDatabase {

        private static final String SEPARATE_TOPIC = "user-activity-events-roundtrip-separate";
        /** Своя база H2 только со схемой журнала — так выглядит отдельная физическая база аудита. */
        private static final String JOURNAL_DATABASE =
                "jdbc:h2:mem:audit-kafka-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";

        @DynamicPropertySource
        static void journalStore(DynamicPropertyRegistry registry) {
            registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
            registry.add("user-audit.store.url", () -> JOURNAL_DATABASE);
            registry.add("user-audit.store.username", () -> "sa");
            registry.add("user-audit.store.password", () -> "");
        }

        @Autowired
        private MockMvc mockMvc;
        @Autowired
        private ObjectMapper objectMapper;
        /** Соединения платформы — не журнала. */
        @Autowired
        private JdbcTemplate jdbcTemplate;
        /** Хранилище журнала — отдельная база. */
        @Autowired
        private AuditStore auditStore;

        private ConfigurableApplicationContext reader;

        @AfterAll
        void stop() {
            if (reader != null) {
                reader.close();
            }
            auditStore.reads().execute("SHUTDOWN");
        }

        @Test
        void userActionReachesItsCardFromTheJournalDatabaseAlone() throws Exception {
            if (reader == null) {
                reader = new SpringApplicationBuilder(JournalConsumerApplication.class)
                        .web(WebApplicationType.NONE)
                        .properties("spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                                "USER_AUDIT_DB_URL=" + JOURNAL_DATABASE,
                                "USER_AUDIT_DB_USERNAME=sa",
                                "USER_AUDIT_DB_PASSWORD=",
                                "user-audit.kafka.topic=" + SEPARATE_TOPIC)
                        .run(READINESS_OVERRIDE);
            }
            String admin = token(mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .header("User-Agent", "JUnit/1")
                    .content(LOGIN_BODY.formatted("admin", "admin"))).andExpect(status().isOk()));
            mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .header("User-Agent", "JUnit/1")
                            .content(LOGIN_BODY.formatted("nobody-" + UUID.randomUUID(), "wrong-password")))
                    .andExpect(status().isUnauthorized());

            JdbcTemplate journal = auditStore.reads();
            await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                    assertThat(journal.queryForList(
                            "SELECT event_type FROM audit.user_activity_events WHERE event_type IN ('LOGIN', 'LOGIN_FAILED')",
                            String.class)).containsExactlyInAnyOrder("LOGIN", "LOGIN_FAILED"));

            // запись появилась только в целевом хранилище: в журнале базы платформы ни одной строки
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isZero();

            long seq = journal.queryForObject("SELECT seq FROM audit.user_activity_events WHERE event_type = 'LOGIN'", Long.class);
            JsonNode card = objectMapper.readTree(mockMvc.perform(get("/api/user-activity/" + seq)
                            .header("Authorization", "Bearer " + admin))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
            assertThat(card.path("action").asText()).isEqualTo("auth.login");
            assertThat(card.path("status_code").asInt()).isEqualTo(200);
            assertThat(journal.queryForObject("SELECT user_id FROM audit.user_activity_events WHERE seq = ?", String.class, seq))
                    .isEqualTo("admin");
        }
    }

    @Test
    void messageInTheTopicIsTheEventContractItself() throws Exception {
        reader();
        UserActivityEvent event = markerEvent(UUID.randomUUID());
        sink.append(List.of(event));

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_events WHERE id = ?",
                        Long.class, event.id())).isEqualTo(1L));
        String json = readMessageOf(event.id().toString(), MARKER_ACTION);
        UserActivityEvent delivered = UserActivityEventJson.read(json);

        assertThat(delivered).isEqualTo(event);
        assertThat(json).contains("\"schema_version\":1").contains("\"occurred_at\":\"2026-12-07T10:15:30Z\"");
        // читатель кладёт строку тем же адаптером записи — вместе со ссылками на сущности (обратный индекс поиска)
        assertThat(jdbcTemplate.queryForList("SELECT r.entity_type || ':' || r.entity_id FROM audit.user_activity_event_refs r"
                + " JOIN audit.user_activity_events e ON e.seq = r.seq WHERE e.id = ?", String.class, event.id()))
                .containsExactly("project:p-" + event.id());
    }

    /** Событие-маркер: его строка в таблице означает, что читатель дошёл до конца отправленного. */
    private static UserActivityEvent markerEvent(UUID id) {
        return new UserActivityEvent(null, id, Instant.parse("2026-12-07T10:15:30Z"), "alice", "Alice A.",
                "USER_MUTATION", MARKER_ACTION, "project", "p-" + id, "Проект", null, "SUCCESS", null, "203.0.113.42",
                "JUnit/1", "PATCH", "/api/projects/p-1", "req-" + id, 204, null, false, 1, Map.of("session", "s-" + id), null, null, null, null);
    }

    private List<String> userIdsOf(String sql) {
        return jdbcTemplate.queryForList(sql, String.class);
    }

    /** Читает топик с начала отдельной группой и возвращает первое сообщение, содержащее обе подстроки. */
    private String readMessageOf(String first, String second) {
        Properties properties = consumerProperties();
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "roundtrip-inspector-" + UUID.randomUUID());
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties)) {
            consumer.subscribe(List.of(TOPIC));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (System.nanoTime() < deadline) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofSeconds(2));
                for (ConsumerRecord<String, String> record : records) {
                    if (record.value().contains("\"" + first + "\"") && record.value().contains("\"" + second + "\"")) {
                        return record.value();
                    }
                }
            }
        }
        throw new AssertionError("no message with '" + first + "' and '" + second + "' in " + TOPIC);
    }

    private static Properties consumerProperties() {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        return properties;
    }

    private static Properties producerProperties() {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        return properties;
    }
}
