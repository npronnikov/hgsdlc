package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Путь от действия пользователя до карточки журнала, когда журнал живёт в отдельной базе
 * ({@code USER_AUDIT_DB_URL}): событие пишет адаптер записи в базу журнала, в базе платформы журнала
 * нет вовсе, а карточку площадка читает из базы журнала. Та же цепочка с основной базой —
 * {@link UserActivityJournalIntegrationTest}, с топиком и отдельным читателем —
 * {@link UserActivityKafkaRoundTripTest}.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivitySeparateStoreJournalTest {

    /** Своя база H2 только со схемой журнала — так выглядит отдельная физическая база аудита. */
    private static final String JOURNAL_DATABASE =
            "jdbc:h2:mem:audit-separate-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
    private static final String LOGIN_BODY = "{\"username\":\"%s\",\"password\":\"%s\"}";

    @DynamicPropertySource
    static void journalStore(DynamicPropertyRegistry registry) {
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

    @AfterAll
    static void closeJournalDatabase() {
        new JdbcTemplate(new DriverManagerDataSource(JOURNAL_DATABASE, "sa", "")).execute("SHUTDOWN");
    }

    @Test
    void userActionReachesItsCardFromTheJournalDatabaseAlone() throws Exception {
        String admin = token(mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY.formatted("admin", "admin"))).andExpect(status().isOk()));
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY.formatted("nobody-" + UUID.randomUUID(), "wrong-password")))
                .andExpect(status().isUnauthorized());

        JdbcTemplate journal = auditStore.reads();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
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

    private String token(ResultActions signedIn) throws Exception {
        MvcResult result = signedIn.andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }
}
