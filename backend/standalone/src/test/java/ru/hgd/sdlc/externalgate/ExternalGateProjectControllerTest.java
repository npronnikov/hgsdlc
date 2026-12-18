package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import java.time.Instant;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.util.UUID;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.http.MediaType;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class ExternalGateProjectControllerTest extends RuntimeIntegrationTestBase {
    @Autowired
    private ExternalAdapterConfigService adapters;

    @Autowired
    private SecretStorePort secrets;

    @Autowired
    private PlatformTransactionManager transactions;

    private Project project;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        adminToken = loginAsTestUser();
        project = createProject("https://example.com/external-gate-project.git");
    }

    @Test
    void providerOptionsComeFromRegisteredImplementations() throws Exception {
        mockMvc.perform(get("/api/external-gates/providers"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/external-gates/providers")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].type").value("gitlab"))
                .andExpect(jsonPath("$.data[0].display_name").value("GitLab CI"))
                .andExpect(jsonPath("$.data[0].poll_interval_seconds").value(30))
                .andExpect(jsonPath("$.data[1].type").value("jenkins"))
                .andExpect(jsonPath("$.data[1].display_name").value("Jenkins"))
                .andExpect(jsonPath("$.data[1].poll_interval_seconds").value(30));
    }

    @Test
    void productOwnerCannotReadOrCreateAdaptersInOwnProject() throws Exception {
        var team = createTeam("external-gate-po");
        Project own = createProject("https://example.com/external-gate-po.git", team.getId());
        String username = "po-gate-" + UUID.randomUUID().toString().substring(0, 8);
        createTeamUser(username, "password123", TeamRole.PRODUCT_OWNER, team.getId());
        String token = login(username, "password123");
        String url = "/api/projects/" + own.getId() + "/external-gates/adapters";

        mockMvc.perform(get(url).header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(url).header("Authorization", "Bearer " + token)
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TEAM_MEMBER", "DEV", "QA", "SA"})
    void teamMemberCanManageAdaptersOnlyInOwnProject(String role) throws Exception {
        var team = createTeam("external-gate-" + role.toLowerCase());
        Project own = createProject("https://example.com/external-gate-member.git", team.getId());
        String username = "member-gate-" + UUID.randomUUID().toString().substring(0, 8);
        createTeamUser(username, "password123", TeamRole.valueOf(role), team.getId());
        String token = login(username, "password123");
        String ownUrl = "/api/projects/" + own.getId() + "/external-gates/adapters";
        String foreignUrl = "/api/projects/" + project.getId() + "/external-gates/adapters";

        mockMvc.perform(get(ownUrl).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        String payload = objectMapper.writeValueAsString(Map.of(
                "providerType", "jenkins",
                "displayName", "Team CI",
                "configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: demo\njob:\n  path: e2e/gate-job\n",
                "secretInput", "test-token",
                "activate", false,
                "completion_mode", "POLLING",
                "completion_timeout_seconds", 300));
        mockMvc.perform(post(ownUrl).header("Authorization", "Bearer " + token)
                        .contentType("application/json").content(payload))
                .andExpect(status().isCreated());
        mockMvc.perform(get(foreignUrl).header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(foreignUrl).header("Authorization", "Bearer " + token)
                        .contentType("application/json").content(payload))
                .andExpect(status().isNotFound());
    }

    @Test
    void adapterViewOmitsPollingIntervalEvenWhenSentByAnOlderClient() throws Exception {
        String url = "/api/projects/" + project.getId() + "/external-gates/adapters";
        var payload = objectMapper.createObjectNode()
                .put("providerType", "jenkins")
                .put("displayName", "Polling CI")
                .put("configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: demo\njob:\n  path: e2e/gate-job\n")
                .put("secretInput", "test-token")
                .put("completion_mode", "POLLING")
                .put("poll_interval_seconds", 50);
        mockMvc.perform(post(url).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(payload.toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.poll_interval_seconds").doesNotExist());
    }

    @Test
    void missingAndForeignAdapterLookTheSameAndOldTeamRouteIsGone() throws Exception {
        String ownUrl = "/api/projects/" + project.getId() + "/external-gates/adapters";
        mockMvc.perform(get(ownUrl).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        mockMvc.perform(get(ownUrl + "/jenkins@missing").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("not_found"));
        mockMvc.perform(get("/api/teams/" + project.getTeamId() + "/external-gates/adapters")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void adapterAndDatabaseSecretAreRolledBackOrCommittedTogether() {
        String id = "jenkins@" + UUID.randomUUID().toString().replace("-", "");
        byte[] token = {1, 2, 3};
        String reference = secrets.store(token);
        Instant now = Instant.now();
        jdbcTemplate.update("""
                INSERT INTO external_adapter_config
                    (id, project_id, provider_type, display_name, active_display_name, config_yaml, config_sha256,
                     secret_ref, status, created_at, updated_at, resource_version)
                VALUES (?, ?, 'jenkins', 'CI', 'CI', 'connection: {}', 'sha', ?, 'ACTIVE', ?, ?, 0)
                """, id, project.getId(), reference, now, now);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            adapters.delete(project.getId(), id);
            status.setRollbackOnly();
        });
        assertThat(adapters.get(id).getSecretRef()).isEqualTo(reference);
        assertThat(secrets.resolve(reference)).isEqualTo(token);

        adapters.delete(project.getId(), id);
        assertThatThrownBy(() -> adapters.get(id)).isInstanceOf(ru.hgd.sdlc.domain.shared.NotFoundException.class);
        assertThatThrownBy(() -> secrets.resolve(reference)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void activeRunBlocksDeleteButFinishedRunRetainsHistoricalBinding() throws Exception {
        String id = "jenkins@" + UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        jdbcTemplate.update("INSERT INTO external_adapter_config "
                + "(id, project_id, provider_type, display_name, active_display_name, config_yaml, config_sha256, "
                + "secret_ref, status, created_at, updated_at, resource_version) "
                + "VALUES (?, ?, 'jenkins', 'CI', 'CI', 'connection: {}', 'sha', ?, 'ACTIVE', ?, ?, 0)",
                id, project.getId(), secrets.store(new byte[] {1, 2, 3}), now, now);
        UUID runId = UUID.randomUUID();
        persistOwnedRunFixture(RunEntity.builder().id(runId).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("flow@test").flowSnapshotJson("{}")
                .status(RunStatus.RUNNING).currentNodeId("gate").featureRequest("test")
                .createdBy("tester").createdAt(now).build());
        jdbcTemplate.update("INSERT INTO run_external_gate_binding "
                + "(id, run_id, node_id, adapter_id, config_yaml, config_sha256, binding_source, bound_at) "
                + "VALUES (?, ?, 'gate', ?, 'connection: {}', 'sha', 'USER_SELECTED', ?)",
                UUID.randomUUID(), runId, id, now);
        String url = "/api/projects/" + project.getId() + "/external-gates/adapters/" + id;
        mockMvc.perform(delete(url).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict());
        org.junit.jupiter.api.Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM external_adapter_config WHERE id = ? AND deleted_at IS NOT NULL", Integer.class, id));

        RunEntity run = runRepository.findById(runId).orElseThrow();
        run.setStatus(RunStatus.FAILED);
        run.setExternalGateRetryReservedAt(now);
        run = runRepository.save(run);
        mockMvc.perform(delete(url).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict());
        run.setExternalGateRetryReservedAt(null);
        run.setStatus(RunStatus.COMPLETED);
        run.setFinishedAt(now);
        runRepository.save(run);
        mockMvc.perform(delete(url).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(url).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM run_external_gate_binding WHERE adapter_id = ?", Integer.class, id));
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM external_adapter_config WHERE id = ? AND active_display_name IS NULL", Integer.class, id));
        String replacementId = "jenkins@" + UUID.randomUUID().toString().replace("-", "");
        jdbcTemplate.update("INSERT INTO external_adapter_config "
                + "(id, project_id, provider_type, display_name, active_display_name, config_yaml, config_sha256, "
                + "secret_ref, status, created_at, updated_at, resource_version) "
                + "VALUES (?, ?, 'jenkins', 'CI', 'CI', 'connection: {}', 'sha', ?, 'ACTIVE', ?, ?, 0)",
                replacementId, project.getId(), secrets.store(new byte[] {4, 5, 6}), now, now);
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM external_adapter_config WHERE id = ?", Integer.class, replacementId));
        String purge = "{\"delete_before\":\"" + now.plusSeconds(120) + "\",\"dry_run\":false}";
        mockMvc.perform(post("/api/runs/purge").header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(purge)).andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM external_adapter_config WHERE id = ?", Integer.class, id));
    }

    @Test
    void purgeDeletesExternalGateChainButDryRunAndOtherRunRemain() throws Exception {
        String id = "jenkins@" + UUID.randomUUID().toString().replace("-", "");
        Instant old = Instant.parse("2026-04-01T00:00:00Z");
        jdbcTemplate.update("INSERT INTO external_adapter_config "
                + "(id, project_id, provider_type, display_name, active_display_name, config_yaml, config_sha256, "
                + "secret_ref, status, created_at, updated_at, resource_version) "
                + "VALUES (?, ?, 'jenkins', 'CI', 'CI', 'connection: {}', 'sha', ?, 'ACTIVE', ?, ?, 0)",
                id, project.getId(), secrets.store(new byte[] {1, 2, 3}), old, old);
        UUID oldRun = persistCompletedRun(old);
        UUID otherRun = persistCompletedRun(Instant.parse("2026-10-01T00:00:00Z"));
        insertGateChain(oldRun, id, old);
        insertGateChain(otherRun, id, old);
        String preview = "{\"delete_before\":\"2026-05-01T00:00:00Z\",\"dry_run\":true}";
        String execute = "{\"delete_before\":\"2026-05-01T00:00:00Z\",\"dry_run\":false}";
        mockMvc.perform(post("/api/runs/purge").header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(preview)).andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(1, count("run_external_gate_binding", oldRun));
        mockMvc.perform(post("/api/runs/purge").header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(execute)).andExpect(status().isOk());
        for (String table : java.util.List.of("external_gate_callback", "external_gate_execution",
                "run_external_gate_binding")) {
            org.junit.jupiter.api.Assertions.assertEquals(0, count(table, oldRun), table);
            org.junit.jupiter.api.Assertions.assertEquals(1, count(table, otherRun), table);
        }
        org.junit.jupiter.api.Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM external_gate_exchange e JOIN external_gate_execution x "
                        + "ON x.id = e.execution_id WHERE x.run_id = ?", Integer.class, oldRun));
        org.junit.jupiter.api.Assertions.assertTrue(runRepository.findById(oldRun).isEmpty());
        org.junit.jupiter.api.Assertions.assertTrue(runRepository.findById(otherRun).isPresent());
    }

    private UUID persistCompletedRun(Instant createdAt) {
        UUID id = UUID.randomUUID();
        RunEntity run = persistOwnedRunFixture(RunEntity.builder().id(id).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("flow@test").flowSnapshotJson("{}")
                .status(RunStatus.COMPLETED).currentNodeId("done").featureRequest("test")
                .createdBy("tester").createdAt(createdAt).build());
        run.setFinishedAt(createdAt.plusSeconds(60));
        runRepository.save(run);
        return id;
    }

    private void insertGateChain(UUID runId, String adapterId, Instant now) {
        UUID bindingId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        UUID attemptId = persistAttemptHistory(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("gate").nodeKind("external_gate").attemptNo(1).currentLine(true)
                .status(NodeExecutionStatus.SUCCEEDED).startedAt(now).finishedAt(now).build()).getId();
        jdbcTemplate.update("INSERT INTO run_external_gate_binding "
                + "(id, run_id, node_id, adapter_id, config_yaml, config_sha256, binding_source, bound_at) "
                + "VALUES (?, ?, 'gate', ?, 'connection: {}', 'sha', 'USER_SELECTED', ?)",
                bindingId, runId, adapterId, now);
        jdbcTemplate.update("INSERT INTO external_gate_execution "
                + "(id, run_id, node_execution_id, node_id, binding_id, adapter_id, provider_type, "
                + "completion_mode, status, deadline_at, started_at, updated_at, resource_version) "
                + "VALUES (?, ?, ?, 'gate', ?, ?, 'jenkins', 'POLLING', 'RESOLVED', ?, ?, ?, 0)",
                executionId, runId, attemptId, bindingId, adapterId, now.plusSeconds(60), now, now);
        jdbcTemplate.update("INSERT INTO external_gate_exchange "
                + "(id, execution_id, sequence_no, direction, exchange_type, request_method, request_url, created_at) "
                + "VALUES (?, ?, 1, 'OUTBOUND', 'poll', 'GET', 'https://example.test', ?)",
                UUID.randomUUID(), executionId, now);
        jdbcTemplate.update("INSERT INTO external_gate_callback "
                + "(id, run_id, execution_id, status, created_at) VALUES (?, ?, ?, 'success', ?)",
                UUID.randomUUID(), runId, executionId, now);
    }

    private int count(String table, UUID runId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + table + " WHERE run_id = ?",
                Integer.class, runId);
    }
}
