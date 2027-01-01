package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalRunCancellationTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired PlatformTransactionManager transactions;

    private UUID project;
    private UUID outside;
    private User developer;
    private String key;

    @BeforeEach
    void configureKey() throws Exception {
        loginFresh("admin", "admin");
        var team = createTeam("cancel-" + UUID.randomUUID()).getId();
        project = createProject("https://example.invalid/a.git", team).getId();
        outside = createProject("https://example.invalid/b.git", team).getId();
        developer = createTeamUser("dev-" + UUID.randomUUID(), "fixture", TeamRole.DEV, team);
        key = keys.createApiKey("cancel", Instant.now().plusSeconds(600), Set.of(project.toString()), "admin",
                new ApiKeyActor(ApiKeyActor.Type.USER, developer.getId())).plaintext();
    }

    private UUID run(UUID projectId, RunStatus state) {
        return persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(projectId)
                .targetBranch("main").flowCanonicalName("stop-flow@test").flowSnapshotJson("{}")
                .checkpointMode("PER_ATTEMPT").status(state).currentNodeId("build")
                .featureRequest("fixture").createdBy("admin").createdAt(Instant.now()).build()).getId();
    }

    private JsonNode cancel(UUID id, UUID operation, int expected) throws Exception {
        var request = post("/api/external/v1/runs/{runId}/cancel", id)
                .header("Authorization", "ApiKey " + key).header("Idempotency-Key", operation);
        var result = mockMvc.perform(request).andExpect(status().is(expected)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    private int stopRequests(UUID id) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE run_id = ? AND event_type = 'run_stop_requested'",
                Integer.class, id);
    }

    @Test
    void replayKeepsAcceptedReceiptAndRechecksPermissions() throws Exception {
        var id = run(project, RunStatus.WAITING_GATE);
        var operation = UUID.randomUUID();
        var accepted = cancel(id, operation, 202);
        assertThat(accepted.path("run_id").asText()).isEqualTo(id.toString());
        assertThat(accepted.path("status").asText()).isEqualTo("STOPPING");
        assertThat(accepted.size()).isEqualTo(2);
        jdbcTemplate.update("UPDATE runs SET status = 'CANCELLED' WHERE id = ?", id);
        assertThat(cancel(id, operation, 202)).isEqualTo(accepted);
        assertThat(cancel(id, UUID.randomUUID(), 200).path("status").asText()).isEqualTo("CANCELLED");
        assertThat(stopRequests(id)).isOne();
        var other = run(project, RunStatus.RUNNING);
        cancel(other, operation, 409);
        developer.setTeamRole(TeamRole.PRODUCT_OWNER);
        developer.setRole(Role.PRODUCT_OWNER);
        developer.setRoles(Set.of(Role.PRODUCT_OWNER));
        userRepository.save(developer);
        cancel(id, operation, 403);
        cancel(other, UUID.randomUUID(), 403);
        developer.setTeamId(createTeam("moved-" + UUID.randomUUID()).getId());
        userRepository.save(developer);
        cancel(id, operation, 404);
        assertThat(stopRequests(other)).isZero();
    }

    @Test
    void requiresAnOperationKeyAndRejectsExtraParameters() throws Exception {
        var id = run(project, RunStatus.RUNNING);
        var endpoint = "/api/external/v1/runs/{runId}/cancel";
        mockMvc.perform(post(endpoint, id).header("Authorization", "ApiKey " + key))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(endpoint, id).header("Authorization", "ApiKey " + key)
                .header("Idempotency-Key", UUID.randomUUID()).contentType("application/json")
                .content("{\"run_id\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(stopRequests(id)).isZero();
    }

    @Test
    void hidesMissingAndOutOfScopeRuns() throws Exception {
        var id = run(outside, RunStatus.RUNNING);
        cancel(id, UUID.randomUUID(), 404);
        cancel(UUID.randomUUID(), UUID.randomUUID(), 404);
        assertThat(stopRequests(id)).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "CANCELLED", "FAILED", "STOPPING"})
    void preservesExistingOutcome(RunStatus state) throws Exception {
        var id = run(project, state);
        var result = cancel(id, UUID.randomUUID(), state == RunStatus.STOPPING ? 202 : 200);
        assertThat(result.path("status").asText()).isEqualTo(state.name());
        assertThat(stopRequests(id)).isZero();
    }

    @Test
    void workerCommitsCompletionWhileCancellationWaitsForRunLock() throws Exception {
        var id = run(project, RunStatus.RUNNING);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var pending = new TransactionTemplate(transactions).execute(tx -> {
                var run = runRepository.findByIdForUpdate(id).orElseThrow();
                run.setStatus(RunStatus.COMPLETED);
                run.setFinishedAt(Instant.now());
                runRepository.flush();
                var request = pool.submit(() -> cancel(id, UUID.randomUUID(), 200));
                // The disposable H2 instance exposes the waiter while this transaction owns the row.
                await().pollInSameThread().atMost(Duration.ofSeconds(5)).until(() -> jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID = SESSION_ID()",
                        Integer.class) > 0);
                return request;
            });
            assertThat(pending.get(10, TimeUnit.SECONDS).path("status").asText()).isEqualTo("COMPLETED");
        }
        assertThat(stopRequests(id)).isZero();
        assertThat(runRepository.findById(id).orElseThrow().getStatus()).isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    void parallelRequestsWithSameAndDifferentKeysRecordOneStop() throws Exception {
        var id = run(project, RunStatus.RUNNING);
        var barrier = new CyclicBarrier(3);
        var operation = UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(3)) {
            var results = java.util.stream.Stream.of(operation, operation, UUID.randomUUID())
                    .map(token -> pool.submit(() -> {
                        barrier.await(10, TimeUnit.SECONDS);
                        return cancel(id, token, 202);
                    })).toList();
            for (var result : results) {
                assertThat(result.get(15, TimeUnit.SECONDS).path("status").asText()).isEqualTo("STOPPING");
            }
        }
        assertThat(stopRequests(id)).isOne();
    }
}
