package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.request.RequestContextHolder;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Отказ и возвращение компонента доходят до журнала тем же путём, что и в бою: исход вызывает
 * переход в источнике доступности, переход пишет событие через общий рекордер и нить записи —
 * и строка появляется в {@code user_activity_events}.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ComponentAvailabilityJournalIntegrationTest {

    private static final String LOGIN_BODY = "{\"username\":\"admin\",\"password\":\"admin\"}";
    /** Имя агента, которое другие тесты этого контекста не используют: серии доступны в памяти контекста. */
    private static final String AGENT = "claude-code-component-test";
    private static final long AWAIT_TIMEOUT_SECONDS = 20;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private IntegrationCallRecorder integrationCalls;
    @Autowired
    private AuditTxService auditTxService;

    @SpyBean
    private JdbcUserActivityStore store;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        // исход компонента рождается вне запроса: в нити теста не должно остаться чужого запроса
        RequestContextHolder.resetRequestAttributes();
    }

    @AfterEach
    void storeAcceptsEventsAgain() {
        reset(store);
    }

    @Test
    void journalStoreOutageIsWrittenWithTheEventsItDelayed() throws Exception {
        String token = adminToken();
        doThrow(new DataAccessResourceFailureException("journal store is down"))
                .when(store).append(any());
        doThrow(new DataAccessResourceFailureException("journal store is down"))
                .when(store).appendInCallerTransaction(any());
        for (int i = 0; i < 3; i++) {
            createConversation(token);
        }
        awaitDeliveryFailing();
        // пока хранилище лежит, событие о нём ждёт записи вместе с остальными
        assertThat(eventsOf(UserActivityType.COMPONENT_UNAVAILABLE)).isEmpty();

        reset(store);

        awaitEvent("component.unavailable", 1);
        awaitEvent("component.recovered", 1);
        UserActivityEventEntity unavailable = eventOf("component.unavailable");
        assertThat(unavailable.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(unavailable.getUserId()).isEqualTo("system");
        assertThat(unavailable.getEntityType()).isEqualTo("journal_store");
        assertThat(unavailable.getEntityId()).isEqualTo("jdbc");
        assertThat(unavailable.getErrorCode()).isEqualTo("store_unavailable");
        assertThat(unavailable.getErrorMessage()).isEqualTo("journal store is down");
        JsonNode details = objectMapper.readTree(unavailable.getDetailsJson());
        assertThat(details.path("component_kind").asText()).isEqualTo("journal_store");
        assertThat(details.path("component").asText()).isEqualTo("jdbc");
        assertThat(details.path("error_code").asText()).isEqualTo("store_unavailable");
        assertThat(details.path("error_message").asText()).isEqualTo("journal store is down");

        assertThat(eventsOf(UserActivityType.COMPONENT_UNAVAILABLE)).hasSize(2);
        UserActivityEventEntity recovered = eventOf("component.recovered");
        assertThat(recovered.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(recovered.getErrorCode()).isNull();
        JsonNode recovery = objectMapper.readTree(recovered.getDetailsJson());
        assertThat(recovery.path("unavailable_seconds").asLong()).isGreaterThanOrEqualTo(0);
        // каждый не принятый заход записи — отказ хранилища
        assertThat(recovery.path("failed_calls").asInt()).isGreaterThanOrEqualTo(1);
        // отложенные изменения дописаны вместе с событиями о хранилище
        awaitEvent("assistant.conversations.create", UserActivityType.USER_MUTATION, 3);
    }

    @Test
    void agentTimeoutIsWrittenOnceAndClosedByTheNextFinishedTurn() throws Exception {
        UUID runId = UUID.randomUUID();
        auditTxService.appendAudit(runId, null, null, "agent_invocation_finished", ActorType.AGENT, AGENT, Map.of(
                "node_id", "ai", "coding_agent", AGENT, "status", "failed", "turn_no", 1,
                "error_code", "ACP_TIMEOUT", "error_message", "ACP call timed out"));
        auditTxService.appendAudit(runId, null, null, "agent_invocation_finished", ActorType.AGENT, AGENT, Map.of(
                "node_id", "ai", "coding_agent", AGENT, "status", "failed", "turn_no", 1,
                "error_code", "ACP_TIMEOUT", "error_message", "ACP call timed out again"));
        auditTxService.appendAudit(runId, null, null, "agent_invocation_finished", ActorType.AGENT, AGENT, Map.of(
                "node_id", "ai", "coding_agent", AGENT, "status", "ok", "turn_no", 2, "stop_reason", "end_turn"));

        awaitEvent("component.recovered", 1);
        Thread.sleep(TimeUnit.MILLISECONDS.toMillis(600));
        assertThat(eventsOf(UserActivityType.COMPONENT_UNAVAILABLE)).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("component.unavailable", "component.recovered");
        UserActivityEventEntity unavailable = eventOf("component.unavailable");
        assertThat(unavailable.getEntityType()).isEqualTo("coding_agent");
        assertThat(unavailable.getEntityId()).isEqualTo(AGENT);
        assertThat(unavailable.getEntityTitleSnapshot()).isEqualTo(AGENT);
        assertThat(unavailable.getErrorCode()).isEqualTo("ACP_TIMEOUT");
        assertThat(unavailable.getErrorMessage()).isEqualTo("ACP call timed out");
        JsonNode details = objectMapper.readTree(unavailable.getDetailsJson());
        assertThat(details.path("component_kind").asText()).isEqualTo("coding_agent");
        assertThat(details.path("component").asText()).isEqualTo(AGENT);
        JsonNode recovery = objectMapper.readTree(eventOf("component.recovered").getDetailsJson());
        assertThat(recovery.path("failed_calls").asInt()).isEqualTo(2);
        assertThat(recovery.path("unavailable_seconds").asLong()).isGreaterThanOrEqualTo(0);
        // события агента в журнале не изменились
        assertThat(eventsOf(UserActivityType.AGENT_EVENT)).hasSize(3);
    }

    @Test
    void webhookTargetIsUnavailableFromServerErrorUntilItAccepts() throws Exception {
        UUID projectId = UUID.randomUUID();
        UUID otherProject = UUID.randomUUID();
        String hook = "release-hook-" + projectId.toString().substring(0, 8);
        integrationCalls.call("webhook", hook, null, projectId, false, "http_503", "HTTP 503");
        integrationCalls.call("webhook", hook, null, projectId, false, "transport_error", "Connection refused");
        // цель с тем же именем в другом проекте отвечает: она другой компонент
        integrationCalls.call("webhook", hook, null, otherProject, true, "http_200", null);
        awaitEvent("component.unavailable", 1);
        assertThat(eventsOf(UserActivityType.COMPONENT_UNAVAILABLE)).hasSize(1);

        integrationCalls.call("webhook", hook, null, projectId, true, "http_200", null);

        awaitEvent("component.recovered", 1);
        assertThat(eventsOf(UserActivityType.COMPONENT_UNAVAILABLE)).hasSize(2);
        UserActivityEventEntity unavailable = eventOf("component.unavailable");
        assertThat(unavailable.getEntityType()).isEqualTo("webhook_target");
        assertThat(unavailable.getEntityId()).isEqualTo(hook);
        assertThat(unavailable.getProjectId()).isEqualTo(projectId);
        assertThat(unavailable.getErrorCode()).isEqualTo("http_503");
        assertThat(unavailable.getErrorMessage()).isEqualTo("HTTP 503");
        UserActivityEventEntity recovered = eventOf("component.recovered");
        assertThat(recovered.getProjectId()).isEqualTo(projectId);
        JsonNode recovery = objectMapper.readTree(recovered.getDetailsJson());
        assertThat(recovery.path("component_kind").asText()).isEqualTo("webhook_target");
        assertThat(recovery.path("project_id").asText()).isEqualTo(projectId.toString());
        assertThat(recovery.path("failed_calls").asInt()).isEqualTo(2);
        // отклонённый по делу вызов недоступностью не считается
        integrationCalls.call("webhook", hook, null, projectId, false, "http_404", "HTTP 404");
        Thread.sleep(TimeUnit.MILLISECONDS.toMillis(600));
        assertThat(eventsOf(UserActivityType.COMPONENT_UNAVAILABLE)).hasSize(2);
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY)).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private void createConversation(String token) throws Exception {
        mockMvc.perform(post("/api/assistant/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"context_key\":\"overview\"}"))
                .andExpect(status().isOk());
    }

    /** Хранилище уже отвергло первую попытку записи: события ждут повтора. */
    private void awaitDeliveryFailing() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (!writer.deliveryFailing()) {
            if (System.nanoTime() >= deadline) {
                fail("the writer did not attempt the queued events");
            }
            Thread.sleep(20);
        }
    }

    private void awaitEvent(String action, int expected) throws InterruptedException {
        awaitEvent(action, UserActivityType.COMPONENT_UNAVAILABLE, expected);
    }

    private void awaitEvent(String action, UserActivityType type, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type).stream().filter(event -> action.equals(event.getAction())).count() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction()).toList());
    }

    private UserActivityEventEntity eventOf(String action) {
        return eventsOf(UserActivityType.COMPONENT_UNAVAILABLE).stream()
                .filter(event -> action.equals(event.getAction())).findFirst()
                .orElseThrow(() -> new AssertionError("no " + action + " event"));
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }
}
