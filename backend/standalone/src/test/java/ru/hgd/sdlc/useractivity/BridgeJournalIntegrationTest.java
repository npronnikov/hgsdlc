package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.request.RequestContextHolder;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * События аудита запуска доходят до журнала тем же путём, что и в бою: через порт хранилища
 * аудита и мост. Здесь — исход и актёр той записи, которая получается из них.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BridgeJournalIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private AuditTxService auditTxService;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private UserRepository users;

    private UUID runId;

    @BeforeEach
    void prepare() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        runId = UUID.randomUUID();
        // системное событие рождается вне запроса: в нити теста не должно остаться чужого запроса
        RequestContextHolder.resetRequestAttributes();
    }

    @AfterEach
    void removeAuditRow() {
        jdbcTemplate.update("DELETE FROM audit_events WHERE run_id = ?", runId);
    }

    @Test
    void clarificationAnsweredThroughTheAuditIsJournaledByTheLogin() throws Exception {
        String username = "br" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "Bridge Product Owner");
        body.put("password", "password123");
        body.put("team_role", "QA");
        body.put("team_id", DEFAULT_TEAM_ID);
        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        User account = users.findByUsername(username).orElseThrow();

        // ответ на уточнение пишет в аудит идентификатор учётной записи
        auditTxService.appendAudit(runId, null, null, "gate_input_submitted", ActorType.HUMAN,
                account.getId().toString(), Map.of("comment", "answered"));

        UserActivityEventEntity effect = await(UserActivityType.GATE_EVENT, "gate.input_submitted");
        assertThat(effect.getUserId()).isEqualTo(username);
        assertThat(effect.getUsernameSnapshot()).isEqualTo("Bridge Product Owner");
        assertThat(effect.getDetailsJson()).contains("\"actor_id\":\"" + username + "\"")
                .doesNotContain(account.getId().toString());
        assertThat(effect.getOnBehalfOf()).isNull();
    }

    @Test
    void continuationRequestedAfterAFailureIsJournaledAsAFailure() throws Exception {
        auditTxService.appendAudit(runId, null, null, "ai_retry_continuation_requested", ActorType.SYSTEM, "runtime",
                Map.of("node_id", "ai", "turn_no", 1, "continuation_no", 1,
                        "error_code", "TRANSITION_NOT_FOUND", "error_message", "route on_fire is not declared"));

        UserActivityEventEntity continuation = await(UserActivityType.AGENT_EVENT, "agent.retry_continuation_requested");
        // успех с кодом и текстом ошибки в одной записи неотличим от настоящей удачи
        assertThat(continuation.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(continuation.getErrorCode()).isEqualTo("TRANSITION_NOT_FOUND");
        assertThat(continuation.getErrorMessage()).isEqualTo("route on_fire is not declared");
        assertThat(continuation.getUserId()).isEqualTo("system");
    }

    // ---------- helpers ----------

    private String adminToken() throws Exception {
        var result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"admin\"}")).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private UserActivityEventEntity await(UserActivityType type, String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(type)) {
                if (action.equals(event.getAction())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " event within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction()).toList());
        return null;
    }
}
