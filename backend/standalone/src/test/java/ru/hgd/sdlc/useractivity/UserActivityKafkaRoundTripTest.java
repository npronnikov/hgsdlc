package ru.hgd.sdlc.useractivity;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import ru.hgd.sdlc.adapters.kafka.KafkaUserActivitySink;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Все три адаптера хранилища на настоящем брокере: площадка пишет события в топик адаптером
 * записи, адаптер чтения читает их и кладёт в базу адаптером записи в базу. Это и есть путь
 * событий, когда аудит становится отдельным сервисом, — здесь он свёрнут в один процесс.
 */
@Testcontainers(disabledWithoutDocker = true)
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "audit.user-activity.sink=kafka",
        "audit.user-activity.kafka.consumer.enabled=true",
        "audit.user-activity.kafka.topic=user-activity-events-roundtrip"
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
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityEventSink sink;

    @Test
    void platformEventsTravelThroughKafkaIntoTheDatabaseAndRedeliveryAddsNothing() throws Exception {
        assertThat(sink).isInstanceOf(KafkaUserActivitySink.class);

        // неудачный вход пишется в Kafka синхронно, успешный — после коммита сессии
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", "JUnit/1")
                        .content(LOGIN_BODY.formatted("nobody-" + UUID.randomUUID(), "wrong-password")))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", "JUnit/1")
                        .content(LOGIN_BODY.formatted("admin", "admin")))
                .andExpect(status().isOk());

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(userIdsOf("SELECT user_id FROM user_activity_events WHERE event_type IN ('LOGIN', 'LOGIN_FAILED')"))
                        .hasSize(2));
        Map<String, Object> login = jdbcTemplate.queryForMap(
                "SELECT user_id, action, result, ip, user_agent, http_path, on_behalf_of, details_json FROM user_activity_events "
                        + "WHERE event_type = 'LOGIN'");
        assertThat(login.get("user_id")).isEqualTo("admin");
        assertThat(login.get("action")).isEqualTo("auth.login");
        assertThat(login.get("result")).isEqualTo("SUCCESS");
        assertThat(login.get("ip")).isEqualTo("127.0.0.1");
        assertThat(login.get("user_agent")).isEqualTo("JUnit/1");
        assertThat(login.get("http_path")).isEqualTo("/api/auth/login");
        assertThat(login.get("details_json")).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT error_code FROM user_activity_events WHERE event_type = 'LOGIN_FAILED'", String.class))
                .isEqualTo("invalid_credentials");

        // повторная доставка того же сообщения: в топике две записи, в таблице одна строка
        String delivered = readMessageOf("auth.login", "SUCCESS");
        UUID marker = UUID.randomUUID();
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(producerProperties())) {
            producer.send(new ProducerRecord<>(TOPIC, "run", delivered)).get(30, TimeUnit.SECONDS);
            producer.send(new ProducerRecord<>(TOPIC, "run", UserActivityEventJson.write(markerEvent(marker))))
                    .get(30, TimeUnit.SECONDS);
        }
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_activity_events WHERE id = ?",
                        Long.class, marker)).isEqualTo(1L));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_activity_events WHERE event_type IN ('LOGIN', 'LOGIN_FAILED')", Long.class))
                .isEqualTo(2L);
    }

    @Test
    void messageInTheTopicIsTheEventContractItself() throws Exception {
        UserActivityEvent event = markerEvent(UUID.randomUUID());
        sink.append(List.of(event));

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_activity_events WHERE id = ?",
                        Long.class, event.id())).isEqualTo(1L));
        String json = readMessageOf(event.id().toString(), MARKER_ACTION);
        UserActivityEvent delivered = UserActivityEventJson.read(json);

        assertThat(delivered).isEqualTo(event);
        assertThat(json).contains("\"schema_version\":1").contains("\"occurred_at\":\"2026-12-07T10:15:30Z\"");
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
