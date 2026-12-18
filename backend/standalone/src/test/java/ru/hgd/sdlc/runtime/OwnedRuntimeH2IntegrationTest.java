package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.events.RunStreamAccess;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.application.settings.port.out.SettingsCommands;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.scheduler.SchedulerEngine;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = HgdSdlcApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class OwnedRuntimeH2IntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired TestRestTemplate http;
    @Autowired WorkerRegistrationSession worker;
    @Autowired RuntimeStartupAdmission startup;
    @LocalServerPort int port;

    @Test
    void httpRunContinuesThroughAcpCommandReworkAndApprovalThenStopsAnotherRun() throws Exception {
        assertThat(startup.isReady()).isTrue();
        assertThat(worker.acceptsWork()).isTrue();
        assertThat(worker.identity().workerId()).isEqualTo("worker_solo");
        assertThat(fixtureContext.getBeansOfType(SchedulerEngine.class)).isEmpty();
        assertThat(fixtureContext.getBeansOfType(WorkerSchedulerReceiver.class)).isEmpty();
        assertThat(fixtureContext.getBean(JobRegistry.class).registrations()).extracting(entry -> entry.job().name())
                .contains("worker-heartbeat", "worker-run-queue")
                .doesNotContain("run-schedule-dispatch", "pr-queue", "catalog-pr-queue", "benchmark-dispatch",
                        "benchmark-evidence", "benchmark-judge", "worker-external-gate-poll", "assistant-chat-expiry", "worker-metric-prune");
        resetRuntimeData();
        var markers = jdbcTemplate.queryForList("SELECT setting_key, setting_value FROM system_settings WHERE setting_key LIKE '%worker_execution_v2%' ORDER BY setting_key");
        assertThat(markers).hasSize(3);
        var changesets = jdbcTemplate.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted");
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), remote);
        fixtureContext.getBean(SettingsCommands.class).save(SystemSetting.builder()
                .settingKey(RunStreamAccess.ENABLED_KEY).settingValue("true")
                .updatedAt(Instant.now()).updatedBy("test").build());
        await().atMost(Duration.ofSeconds(5)).until(fixtureContext.getBean(RunStreamAccess.class)::enabled);
        awaitWorkerSettingsApplied(worker.identity().workerId());
        var project = createProject(remote);
        var flow = createPublishedFlow("current-h2-tick", """
                id: current-h2-tick
                version: "1.0"
                canonical_name: current-h2-tick@1.0
                title: Current runtime tick
                status: published
                start_node_id: prepare
                failure_node_id: complete
                nodes:
                  - id: prepare
                    title: Prepare
                    type: ai
                    routing_type: static
                    instruction: Prepare the change.
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: verify}
                    on_failure: {transition: complete}
                  - id: verify
                    title: Verify
                    type: command
                    instruction: printf 'verified'
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: review}
                  - id: review
                    title: Review
                    type: human_approval
                    assignee: DEV
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve: {transition: complete}
                    on_rework: {transition: prepare}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "prepare");
        String token = loginAsAdmin();
        UUID run = launch(token, project.getId(), flow.getCanonicalName());
        wakeOwnedRun(run);
        waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
        var first = waitForGateStatus(run, Duration.ofSeconds(15), GateStatus.AWAITING_ASSIGNEE_DECISION);
        assertThat(jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id=?", String.class, run))
                .isEqualTo(worker.identity().workerId());
        assertThat(jdbcTemplate.queryForList("SELECT node_kind FROM node_executions WHERE run_id=? AND status='SUCCEEDED'", String.class, run))
                .containsExactlyInAnyOrder("ai", "command");
        assertSnapshot(token, run);

        var rework = http.exchange("/api/gates/" + first.getId() + "/request-rework", HttpMethod.POST,
                request(token, Map.of("expected_gate_version", first.getResourceVersion(),
                        "comment", "Refine", "instruction", "Repeat preparation", "keep_changes", true,
                        "session_policy", "new_session", "reviewed_artifact_version_ids", List.of())), String.class);
        assertThat(rework.getStatusCode()).as(rework.getBody()).isEqualTo(HttpStatus.ACCEPTED);
        wakeOwnedRun(run);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(run)).anySatisfy(gate -> {
                    assertThat(gate.getId()).isNotEqualTo(first.getId());
                    assertThat(gate.getStatus()).isEqualTo(GateStatus.AWAITING_ASSIGNEE_DECISION);
                }));
        var second = waitForGateStatus(run, Duration.ofSeconds(15), GateStatus.AWAITING_ASSIGNEE_DECISION);
        var approval = http.exchange("/api/gates/" + second.getId() + "/approve", HttpMethod.POST,
                request(token, Map.of("expected_gate_version", second.getResourceVersion(), "comment", "Approved",
                        "reviewed_artifact_version_ids", List.of())), String.class);
        assertThat(approval.getStatusCode()).as(approval.getBody()).isEqualTo(HttpStatus.ACCEPTED);
        wakeOwnedRun(run);
        waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.COMPLETED);
        assertThat(gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(run)).extracting(gate -> gate.getStatus())
                .contains(GateStatus.REWORK_REQUESTED, GateStatus.APPROVED);
        var detail = http.exchange("/api/runs/" + run, HttpMethod.GET, request(token, null), String.class);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(detail.getBody()).path("data").path("status").asText()).isEqualTo("completed");

        UUID stopped = launch(token, project.getId(), flow.getCanonicalName());
        wakeOwnedRun(stopped);
        waitForRunStatus(stopped, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
        var cancellation = http.exchange("/api/runs/" + stopped + "/cancel", HttpMethod.POST, request(token, null), String.class);
        assertThat(cancellation.getStatusCode()).as(cancellation.getBody()).isEqualTo(HttpStatus.ACCEPTED);
        wakeOwnedRun(stopped);
        waitForRunStatus(stopped, Duration.ofSeconds(15), RunStatus.CANCELLED);

        UUID resetRun = launch(token, project.getId(), flow.getCanonicalName());
        wakeOwnedRun(resetRun);
        waitForRunStatus(resetRun, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
        String revision = jdbcTemplate.queryForObject("SELECT setting_value FROM system_settings WHERE setting_key='_internal.settings_revision'", String.class);
        resetRuntimeData();
        resetRuntimeData();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForList("SELECT setting_key, setting_value FROM system_settings WHERE setting_key LIKE '%worker_execution_v2%' ORDER BY setting_key"))
                .isEqualTo(markers);
        assertThat(jdbcTemplate.queryForList("SELECT worker_id FROM run_workers", String.class)).containsExactly("worker_solo");
        assertThat(jdbcTemplate.queryForList("SELECT incarnation_id FROM run_workers", UUID.class)).containsExactly(worker.identity().incarnationId());
        assertThat(jdbcTemplate.queryForObject("SELECT setting_value FROM system_settings WHERE setting_key='_internal.settings_revision'", String.class)).isEqualTo(revision);
        assertThat(jdbcTemplate.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted"))
                .isEqualTo(changesets);
    }

    private UUID launch(String token, UUID project, String flowName) throws Exception {
        var response = http.exchange("/api/runs", HttpMethod.POST, request(token, Map.of("project_id", project,
                "flow_canonical_name", flowName, "feature_request", "Verify actual worker tick",
                "publish_mode", "local", "ai_session_mode", "isolated_attempt_sessions")), String.class);
        assertThat(response.getStatusCode()).as(response.getBody()).isEqualTo(HttpStatus.CREATED);
        return UUID.fromString(objectMapper.readTree(response.getBody()).path("data").path("run_id").asText());
    }

    private HttpEntity<?> request(String token, Object body) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        return new HttpEntity<>(body, headers);
    }

    private void assertSnapshot(String token, UUID runId) throws Exception {
        var connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/api/events/runs?runId=" + runId).toURL().openConnection();
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Accept", "text/event-stream");
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        try {
            assertThat(connection.getResponseCode()).isEqualTo(200);
            assertThat(connection.getContentType()).startsWith("text/event-stream");
            try (var stream = new BufferedReader(new InputStreamReader(connection.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                assertThat(stream.readLine()).isEqualTo("event:run.snapshot");
                String data = stream.readLine();
                assertThat(data).startsWith("data:");
                var snapshot = objectMapper.readTree(data.substring("data:".length()));
                assertThat(snapshot.path("runs").size()).isEqualTo(1);
                var run = snapshot.path("runs").get(0);
                assertThat(run.path("runId").asText()).isEqualTo(runId.toString());
                assertThat(run.path("status").asText()).isEqualTo(RunStatus.WAITING_GATE.name());
            }
        } finally {
            connection.disconnect();
        }
    }
}
