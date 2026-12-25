package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Возобновление досылки приостановленных доставок вебхука сам вебхук не меняет, но это успешный
 * запрос изменения — строку пишет перехватчик; число возобновлённых доставок журнал не знает.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=standalone", "hgsdlc.scheduler.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WebhookResumeJournalIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String RESUME = "projects.webhooks.outbound.resume";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    private String adminToken;

    @BeforeEach
    void resetJournal() throws Exception {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
        adminToken = adminToken();
    }

    /** Строка журнала — событие под именем маршрута; сведений службы о числе доставок в ней нет. */
    @Test
    void resumeOfPausedDeliveriesIsJournaledByTheInterceptorRow() throws Exception {
        ProjectRun run = projectWithRun();
        UUID projectId = run.projectId();
        UUID hookId = hook(projectId);
        deliver(run, hookId, 3);

        mockMvc.perform(json(post("/api/projects/" + projectId + "/webhooks/outbound/" + hookId + "/resume"), adminToken))
                .andExpect(status().isOk());

        UserActivityEventEntity event = awaitAction(RESUME);
        assertThat(event.getEventType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(event.getEntityType()).isEqualTo("outbound_webhook");
        assertThat(event.getEntityId()).isEqualTo(hookId.toString());
        // состояние вебхука журнал не читает: объект назван идентификатором, без заголовка и снимков
        assertThat(event.getEntityTitleSnapshot()).isNull();
        assertThat(event.getResult().name()).isEqualTo("SUCCESS");
        assertThat(event.getProjectId()).isEqualTo(projectId);
        assertThat(event.getUserId()).isEqualTo("admin");
        assertThat(event.getStatusCode()).isEqualTo(200);
        // строка — только факт запроса: без числа возобновлённых доставок и без секрета вебхука (сведений может не быть вовсе)
        assertThat(String.valueOf(event.getDetailsJson())).doesNotContain("resumed_count").doesNotContain("hook-secret-canary");
    }

    // ---------- helpers ----------

    /** Проект с запуском: доставка ссылается на запуск, а запуск — на проект с командой и провайдером. */
    private record ProjectRun(UUID projectId, UUID runId) {
    }

    private ProjectRun projectWithRun() {
        UUID projectId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        UUID providerId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID workerId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                teamId, "Resume journal team " + projectId.toString().substring(0, 8));
        jdbcTemplate.update("INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at) VALUES (?,?,'GITHUB',now(),now())",
                providerId, "Resume journal SCM " + projectId.toString().substring(0, 8));
        jdbcTemplate.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, projectId, "Resume journal project", teamId, providerId);
        jdbcTemplate.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key)
                VALUES (?,?,'http://worker.invalid','UNREACHABLE',now(),0,'/tmp/resume-journal','local')
                """, workerId, UUID.randomUUID());
        jdbcTemplate.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,
                    workspace_root,worker_id)
                VALUES (?,?,'main','test@1','{}','COMPLETED','done','test','actor',now(),'resume-branch',
                    'REQUIRE_ALL_GATES','RUN_CONSOLE','/tmp/resume-journal',?)
                """, runId, projectId, workerId);
        return new ProjectRun(projectId, runId);
    }

    private UUID hook(UUID projectId) throws Exception {
        MvcResult created = mockMvc.perform(json(post("/api/projects/" + projectId + "/webhooks/outbound"), adminToken)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "resume-journal-hook", "display_name", "Resume journal hook",
                                "url", "https://webhook.invalid/hook", "method", "POST", "event", "RUN_COMPLETED",
                                "header_name", "Authorization", "token", "hook-secret-canary"))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(data(created).path("id").asText());
    }

    /** {@code paused} приостановленных доставок (секрет был недоступен) и столько же ожидает своей очереди. */
    private void deliver(ProjectRun run, UUID hookId, int paused) {
        for (int i = 0; i < paused; i++) {
            insertDelivery(run.runId(), hookId, "SECRET_UNAVAILABLE");
            insertDelivery(run.runId(), hookId, null);
        }
    }

    private void insertDelivery(UUID runId, UUID hookId, String pauseReason) {
        UUID id = UUID.randomUUID();
        if (pauseReason == null) {
            jdbcTemplate.update("""
                    INSERT INTO notification_deliveries(id,run_id,hook_id,event,payload_json,created_at,next_attempt_at,
                        attempt_count)
                    VALUES (?,?,?,'RUN_COMPLETED','{}',now(),now(),0)
                    """, id, runId, hookId);
            return;
        }
        jdbcTemplate.update("""
                INSERT INTO notification_deliveries(id,run_id,hook_id,event,payload_json,created_at,next_attempt_at,
                    attempt_count,pause_reason,paused_at)
                VALUES (?,?,?,'RUN_COMPLETED','{}',now(),now(),3,?,now())
                """, id, runId, hookId, pauseReason);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String token) {
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn();
        return data(result).path("token").asText();
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private UserActivityEventEntity awaitAction(String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.USER_MUTATION)) {
                if (action.equals(event.getAction())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no journal event " + action + "; found "
                + eventsOf(UserActivityType.USER_MUTATION).stream().map(UserActivityEventEntity::getAction).toList());
    }
}
