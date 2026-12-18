package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.scheduling.*;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.scheduler.SchedulerDiagnostics;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext
@Testcontainers(disabledWithoutDocker = true)
class SchedulerDiagnosticsControllerTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    private static final Instant NOW = Instant.parse("2026-12-18T00:00:00Z");
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockBean SchedulerDiagnostics scheduler;
    @MockBean SchedulerHistoryQueries history;

    @Test
    void settingsViewAllowsReadOnlyTeamMemberToReadBoundedHistoryAndDeliveryDetails() throws Exception {
        mvc.perform(get("/api/settings/jobs/history")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/settings/jobs/history/{invocationId}/deliveries", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(history);
        String token = teamMember();
        when(scheduler.snapshot()).thenReturn(new SchedulerDiagnostics.Snapshot(true, true, NOW, NOW, List.of()));
        mvc.perform(get("/api/settings/jobs").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.local").isArray())
                .andExpect(jsonPath("$.data.scheduler.running").value(true));
        mvc.perform(get("/api/runtime/server-state/workers").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.scheduler_embedded").value(true));
        SchedulerExecution first = execution(), second = execution(), third = execution();
        var filter = new SchedulerHistoryQueries.Filter(SchedulerJobName.PR_QUEUE, "worker-a", SchedulerExecutionState.SUCCEEDED, 4, 3);
        when(history.executions(filter)).thenReturn(List.of(first, second, third));
        mvc.perform(get("/api/settings/jobs/history").param("job_name", "pr-queue").param("worker_id", "worker-a")
                        .param("state", "succeeded").param("offset", "4").param("limit", "2")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.entries.length()").value(2))
                .andExpect(jsonPath("$.data.entries[0].task.invocationId").value(first.task().invocationId().toString()))
                .andExpect(jsonPath("$.data.entries[0].result.summary.processed").value(7))
                .andExpect(jsonPath("$.data.offset").value(4)).andExpect(jsonPath("$.data.hasMore").value(true));
        var delivery = new SchedulerDeliveryAttempt(UUID.randomUUID(), first.task().invocationId(), SchedulerDeliveryAttempt.Action.EXECUTE,
                first.target(), null, NOW, NOW.plusSeconds(1), SchedulerDeliveryAttempt.Outcome.ACCEPTED, 202, null);
        when(history.deliveries(first.task().invocationId(), 0, 3)).thenReturn(List.of(delivery));
        mvc.perform(get("/api/settings/jobs/history/{invocationId}/deliveries", first.task().invocationId())
                        .param("limit", "2").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.entries[0].outcome").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.entries[0].httpStatus").value(202))
                .andExpect(jsonPath("$.data.hasMore").value(false));
        mvc.perform(get("/api/settings/jobs/history").param("limit", "101").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/settings/jobs/history").param("job_name", "unknown").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/settings/jobs/history/{invocationId}/deliveries", first.task().invocationId())
                .param("offset", "-1").header("Authorization", "Bearer " + token)).andExpect(status().isBadRequest());
        verify(history).executions(filter);
        verify(history).deliveries(first.task().invocationId(), 0, 3);
        verifyNoMoreInteractions(history);
    }

    private SchedulerExecution execution() {
        var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, "worker-a", NOW);
        return new SchedulerExecution(task, SchedulerTarget.worker("worker-a", UUID.randomUUID()), SchedulerExecutionState.SUCCEEDED,
                1, NOW, NOW, null, NOW.plusSeconds(1), SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(7, 0, 0, 0)), NOW.plusSeconds(2));
    }

    private String teamMember() throws Exception {
        String username = "scheduler_view_" + UUID.randomUUID().toString().substring(0, 8);
        String admin = login("admin", "admin");
        mvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of(
                                "username", username, "display_name", "Scheduler Reader", "password", "password123",
                                "team_role", "TEAM_MEMBER", "team_id", "00000000-0000-0000-0000-000000000001"))))
                .andExpect(status().isCreated());
        return login(username, "password123");
    }

    private String login(String username, String password) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).path("data").path("token").asText();
    }
}
