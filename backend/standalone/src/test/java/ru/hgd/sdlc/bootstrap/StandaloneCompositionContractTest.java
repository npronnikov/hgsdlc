package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockReset;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpDeferredCleanup;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.StubAcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.StubCodingAgentModelCatalogAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentCheckQueries;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelCatalogCommands;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelQueries;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.application.execution.port.out.LocalRunCodeReader;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedStepTransitions;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.scheduling.LocalSchedulerWorkerDelivery;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDelivery;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.ExecutionSettingsRevisions;
import ru.hgd.sdlc.application.settings.ExecutionSettingsSnapshot;
import ru.hgd.sdlc.application.settings.ExecutionSettingsSnapshotReader;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.scheduler.SchedulerEngine;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestSchedulerJobSelectionConfiguration.class)
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=standalone", "hgsdlc.worker.cleanup-enabled=false", "HGSDLC_WORKER_CLEANUP_ENABLED=false",
        "hgsdlc.scheduler.enabled=true", "test.scheduler.jobs=run-schedule-dispatch",
        "hgsdlc.scheduler.polling-interval=100ms",
        "runtime.scheduler.run-schedules.dispatch-interval-ms=200",
        "test.scheduler.calendar-initial-delay=0ms"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class StandaloneCompositionContractTest extends RuntimeIntegrationTestBase {
    @Autowired WorkerRegistrationSession worker;
    @Autowired ExecutionSettingsSnapshotReader snapshot;
    @Autowired WorkerSettingQueries workerSettings;
    @Autowired OwnedRunScheduleState calendar;
    @SpyBean(reset = MockReset.NONE) RuntimeStartupAdmission startupAdmission;

    @Test
    void registersOneOwnerAndPublicSchedulerWithLocalDelivery() {
        assertThat(fixtureContext.getBeansOfType(WorkerRegistrationSession.class)).hasSize(1);
        assertThat(fixtureContext.getBeansOfType(WorkerRuntimeLifecycle.class)).hasSize(1);
        assertThat(fixtureContext.getBeansOfType(OwnedRunStartupRecovery.class)).hasSize(1);
        assertThat(fixtureContext.getBeansOfType(RuntimeStartupAdmission.class)).hasSize(1);
        assertThat(fixtureContext.getBeansOfType(ProjectAccess.class)).containsOnlyKeys("projectAuthorization");
        assertThat(fixtureContext.getBeansOfType(CodingAgentCheckQueries.class)).containsOnlyKeys("codingAgentCheckService");
        assertThat(fixtureContext.getBeansOfType(CodingAgentModelQueries.class)).hasSize(1);
        assertThat(fixtureContext.getBeansOfType(CodingAgentModelCatalogCommands.class)).containsOnlyKeys("codingAgentModelCatalogCommands");
        assertThat(startupAdmission.isReady()).isTrue();
        verify(startupAdmission, times(1)).applicationReady();
        assertThat(worker.acceptsWork()).isTrue();
        awaitWorkerSettingsApplied(worker.identity().workerId());
        assertThat(fixtureContext.getBeansOfType(SchedulerEngine.class)).hasSize(1);
        assertThat(fixtureContext.getBean(SchedulerEngine.class).isRunning()).isTrue();
        assertThat(fixtureContext.getBeansOfType(RunScheduleDispatchJob.class)).hasSize(1);
        assertThat(fixtureContext.getBeansOfType(WorkerSchedulerReceiver.class)).hasSize(1);
        assertThat(fixtureContext.getBean(SchedulerWorkerDelivery.class)).isInstanceOf(LocalSchedulerWorkerDelivery.class);
        assertThat(fixtureContext.getBeansOfType(ScheduledJobHandler.class).values())
                .filteredOn(handler -> handler.job() == SchedulerJobName.RUN_SCHEDULE_DISPATCH).hasSize(1);
        assertThat(fixtureContext.containsBean("workerWorkspaceCleanupJob")).isTrue();
        assertThat(fixtureContext.containsBean("workerWorkspaceCleanupSchedule")).isFalse();
        assertThat(fixtureContext.containsBean("workerWorkspaceCleanupExecutor")).isTrue();
        assertThat(fixtureContext.getBean(JobRegistry.class).registrations())
                .extracting(registration -> registration.job().name())
                .containsExactlyInAnyOrder("acp-deferred-cleanup",
                        "server-metric-sample", "workspace-cleanup-queue", "worker-heartbeat", "worker-run-queue",
                        "session-expiry-sweep");
        assertThat(fixtureContext.getBeansOfType(RunEventPublisher.class)).hasSize(1);
        assertThat(fixtureContext.getBeansOfType(AssistantEventPublisher.class)).hasSize(1);
    }

    @Test
    void registersOneOfEachOwnedExecutionService() {
        for (Class<?> service : List.of(AcpProcessLauncher.class, AcpProcessManager.class, AcpDeferredCleanup.class,
                AcpRuntimeAdapter.class, AssistantAcpAdapter.class, AssistantAcpSessionStore.class,
                GateConversationAcpAdapter.class, GateAskService.class, OwnedAcpAttemptStart.class,
                OwnedStepTransitions.class, DebugContinuationService.class, OwnedBenchmarkDispatcher.class,
                OwnedBenchmarkEvidenceService.class,
                OwnedBenchmarkGateDispatch.class, OwnedBenchmarkJudge.class, OwnedRunDispatcher.class,
                LocalRunCodeReader.class, ProcessExecutionPort.class)) {
            assertThat(fixtureContext.getBeansOfType(service)).as(service.getSimpleName()).hasSize(1);
        }
    }

    @Test
    void ordinaryTestProfileUsesRealRuntimeAndOnlyItsCurrentFixtures() {
        assertThat(fixtureContext.getBean(AcpRuntimePort.class)).isInstanceOf(AcpRuntimeAdapter.class);
        assertThat(fixtureContext.getBeansOfType(E2eStubCodingAgentSeed.class)).isEmpty();
        assertThat(fixtureContext.getBeansOfType(E2eRunEventsSeed.class)).isEmpty();
        assertThat(fixtureContext.getBeansOfType(StubCodingAgentModelCatalogAdapter.class)).isEmpty();
        assertThat(fixtureContext.getBeansOfType(StubAcpRuntimeAdapter.class)).isEmpty();
        assertThat(passwordEncoder.encode("test-password")).startsWith("$2a$04$");
    }

    @Test
    void eachExecutionPortHasOneBindingAndStoredWorkspaceWinsOverSettings() {
        assertThat(fixtureContext.getBeansOfType(AcpProcessSettings.class)).containsOnlyKeys("acpProcessSettings");
        assertThat(fixtureContext.getBeansOfType(AiNodeExecutionSettings.class)).containsOnlyKeys("aiNodeExecutionSettings");
        assertThat(fixtureContext.getBeansOfType(RunGitIdentitySettings.class)).containsOnlyKeys("runGitIdentitySettings");
        assertThat(fixtureContext.getBeansOfType(WorkspaceRootProvider.class)).containsOnlyKeys("workspaceRootProvider");
        var provider = fixtureContext.getBean(WorkspaceRootProvider.class);
        var paths = fixtureContext.getBean(RunWorkspacePaths.class);
        UUID runId = UUID.randomUUID();
        Path configured = tempDir.resolve("configured").toAbsolutePath().normalize();
        Path stored = tempDir.resolve("saved-run").toAbsolutePath().normalize();
        withRawSetting(SettingsService.WORKSPACE_ROOT_KEY, configured.toString(), () -> {
            assertThat(worker.workspaceRoot()).isNotEqualTo(configured.toString()).isNotEqualTo(stored.toString());
            assertThat(settingsService.getWorkspaceRoot()).isEqualTo(configured.toString());
            assertThat(provider.getWorkspaceRoot()).isEqualTo(worker.workspaceRoot());
            assertThat(paths.resolveRunRoot(null, runId)).isEqualTo(RunWorkspaceRoot.resolve(Path.of(worker.workspaceRoot()), runId));
            assertThat(paths.resolveRunRoot(stored.toString(), runId)).isEqualTo(stored);
        });
    }

    @Test
    void executionPortsReadTimeoutAndAgentSettingsIndependentlyOfCapacitySnapshot() {
        var process = fixtureContext.getBean(AcpProcessSettings.class);
        var ai = fixtureContext.getBean(AiNodeExecutionSettings.class);
        var previous = snapshot.readAfter(-1).orElseThrow();
        withRawSetting(SettingsService.AI_TIMEOUT_SECONDS_KEY, "420", () ->
                withRawSetting(SettingsService.CODING_AGENT_KEY, " claude ", () ->
                        withRawSetting(SettingsService.AGENT_LAUNCH_COMMAND_KEY_PREFIX + "claude", "claude --acp", () -> {
                            assertThat(process.getAiTimeoutSeconds()).isEqualTo(420);
                            assertThat(ai.getAiTimeoutSeconds()).isEqualTo(420);
                            assertThat(ai.getRuntimeCodingAgent()).isEqualTo("claude");
                            assertThat(process.getRuntimeAgentLaunchCommand("claude")).isEqualTo("claude --acp");
                            assertThat(settingsService.getRuntimeSettings().aiTimeoutSeconds()).isEqualTo(420);
                        })));
        withRawSetting(SettingsService.AI_TIMEOUT_SECONDS_KEY, "invalid", () -> {
            assertThatThrownBy(process::getAiTimeoutSeconds).isInstanceOf(NumberFormatException.class);
            assertThatThrownBy(ai::getAiTimeoutSeconds).isInstanceOf(NumberFormatException.class);
            assertThat(settingsService.getRuntimeSettings().aiTimeoutSeconds()).isEqualTo(900);
            assertThat(snapshot.readAfter(-1)).contains(previous);
        });
    }

    @Test
    void technicalGateGitIdentityUsesNormalizedDefaultsAndPersistedValues() {
        var defaults = new RunGitIdentitySettings.Identity(SettingsService.DEFAULT_LOCAL_GIT_USERNAME,
                SettingsService.DEFAULT_LOCAL_GIT_EMAIL);
        withRawSetting(RunGitIdentitySettings.USERNAME_KEY, null, () ->
                withRawSetting(RunGitIdentitySettings.EMAIL_KEY, " ", () -> assertGitIdentity(defaults)));
        withRawSetting(RunGitIdentitySettings.USERNAME_KEY, "  Technical Test  ", () ->
                withRawSetting(RunGitIdentitySettings.EMAIL_KEY, "  legacy-email  ", () ->
                        assertGitIdentity(new RunGitIdentitySettings.Identity("Technical Test", "legacy-email"))));
    }

    @Test
    void publicAndPhysicalQuotaSnapshotsAgreeForDefaultsBlankAndLegacyLimits() {
        assertThat(fixtureContext.getBeansOfType(ExecutionSettingsSnapshotReader.class)).hasSize(1);
        var narrowWorkerSnapshot = new ExecutionSettingsRevisions(workerSettings);
        withQuotaSettings(null, null, null, () -> assertQuotas(narrowWorkerSnapshot, new AcpCapacityLimits(4, 2, 1)));
        withQuotaSettings("", " ", "", () -> assertQuotas(narrowWorkerSnapshot, new AcpCapacityLimits(4, 2, 1)));
        withQuotaSettings("8", "2", "3", () -> assertQuotas(narrowWorkerSnapshot, new AcpCapacityLimits(8, 2, 3)));
        withQuotaSettings("3", "2", "1", () -> assertQuotas(narrowWorkerSnapshot, new AcpCapacityLimits(3, 2, 0)));
        withQuotaSettings("invalid", "2", "1", () -> {
            assertUnreadable(snapshot);
            assertUnreadable(narrowWorkerSnapshot);
        });
        withRawSetting(WorkerExecutionSettings.REVISION_KEY, "invalid", () ->
                assertThatThrownBy(() -> snapshot.readAfter(-1)).isInstanceOf(IllegalStateException.class));
    }

    @Test
    void corruptNonCapacitySettingsLeaveTheWorkerCapacitySnapshotReadable() {
        var narrowWorkerSnapshot = new ExecutionSettingsRevisions(workerSettings);
        ExecutionSettingsSnapshot previous = snapshot.readAfter(-1).orElseThrow();
        var identity = fixtureContext.getBean(RunGitIdentitySettings.class).runtimeGitIdentity();
        for (String key : new String[]{SettingsService.PROMPT_LANGUAGE_KEY, SettingsService.CATALOG_PUBLISH_MODE_KEY,
                SettingsService.WORKSPACE_RETENTION_DAYS_TERMINAL_KEY}) {
            withRawSetting(key, "invalid", () -> {
                assertThatThrownBy(settingsService::getRuntimeSettings).isInstanceOf(ValidationException.class);
                assertThat(snapshot.readAfter(-1)).contains(previous);
                assertThat(narrowWorkerSnapshot.readAfter(-1)).contains(previous);
                assertGitIdentity(identity);
            });
        }
        assertThat(snapshot.readAfter(-1)).contains(previous);
        awaitWorkerSettingsApplied(worker.identity().workerId());
    }

    @Test
    void corruptedCapacityRevisionRetainsTheAppliedRevisionUntilCorrected() {
        var registry = fixtureContext.getBean(WorkerRegistryRepository.class);
        var lifecycle = fixtureContext.getBean(WorkerRuntimeLifecycle.class);
        awaitWorkerSettingsApplied(worker.identity().workerId());
        long previous = registry.findByWorkerId(worker.identity().workerId()).orElseThrow().settingsAppliedRevision();
        long desired = previous + 1;

        try {
            withRawSetting(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY, "invalid", () -> {
                jdbcTemplate.update("UPDATE system_settings SET setting_value=? WHERE setting_key=?",
                        Long.toString(desired), WorkerExecutionSettings.REVISION_KEY);
                lifecycle.refreshSettings();
                var failed = registry.findByWorkerId(worker.identity().workerId()).orElseThrow();
                assertThat(failed.settingsAppliedRevision()).isEqualTo(previous);
                assertThat(failed.settingsApplyJson()).contains("SETTINGS_APPLY_FAILED");
                assertThat(registry.findAssignableWorkers(worker.executionProfileKey(), desired, Duration.ofMinutes(2))).isEmpty();
            });
        } finally {
            lifecycle.refreshSettings();
        }
        awaitWorkerSettingsApplied(worker.identity().workerId());
        assertThat(registry.findAssignableWorkers(worker.executionProfileKey(), desired, Duration.ofMinutes(2)))
                .containsExactly(worker.identity());
    }

    @Test
    void calendarEngineWakesTheOwnedRunOnceThroughLocalReceiverAndJournal() throws Exception {
        var remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(Path.of(worker.workspaceRoot()), remote);
        var project = createProject(remote);
        String flowId = "standalone-local-calendar";
        var flow = createPublishedFlow(flowId, terminalFlowFixtureYaml(flowId), "complete");
        String token = loginFresh("admin", "admin");
        String body = objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(), "target_branch", "main",
                "feature_request", "local calendar wake", "publish_mode", "local",
                "ai_session_mode", "isolated_attempt_sessions", "gate_mode", "require_all_gates",
                "cron_expr", "0 0 * * * *", "timezone", "UTC", "overlap_strategy", "skip"));
        var response = mockMvc.perform(post("/api/run-schedules").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID scheduleId = UUID.fromString(objectMapper.readTree(response).path("data").path("id").asText());
        Instant due = calendar.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(10);
        jdbcTemplate.update("UPDATE run_schedules SET next_fire_at=? WHERE id=?", due.atOffset(ZoneOffset.UTC), scheduleId);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbcTemplate.queryForList(
                "SELECT id FROM runs WHERE schedule_id=?", UUID.class, scheduleId)).hasSize(1));
        UUID runId = jdbcTemplate.queryForObject("SELECT id FROM runs WHERE schedule_id=?", UUID.class, scheduleId);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(jdbcTemplate.queryForList("""
                    SELECT d.outcome FROM scheduler_delivery_attempts d
                    JOIN scheduler_job_executions e ON e.invocation_id=d.invocation_id
                    WHERE d.run_id=? AND d.action='WAKE' AND d.target_id=? AND d.incarnation_id=?
                      AND d.http_status=202 AND e.job_name='run-schedule-dispatch' AND e.state='SUCCEEDED'
                    """, String.class, runId, worker.identity().workerId(), worker.identity().incarnationId()))
                    .containsExactly("ACCEPTED");
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM scheduler_delivery_attempts WHERE run_id=?",
                    Integer.class, runId)).isEqualTo(1);
        });
        waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED);
        await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(jdbcTemplate.queryForList("SELECT worker_id FROM runs WHERE schedule_id=?", String.class, scheduleId))
                    .containsExactly(worker.identity().workerId());
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM scheduler_delivery_attempts WHERE run_id=?",
                    Integer.class, runId)).isEqualTo(1);
        });
    }

    private void assertQuotas(ExecutionSettingsSnapshotReader narrow, AcpCapacityLimits expected) {
        var actual = snapshot.readAfter(-1).orElseThrow();
        assertThat(actual.capacityLimits()).isEqualTo(expected);
        assertThat(narrow.readAfter(-1)).contains(actual);
        assertThat(fixtureContext.getBean(AcpProcessSettings.class).getAcpCapacityLimits()).isEqualTo(expected);
        assertThat(snapshot.readAfter(actual.revision())).isEmpty();
    }

    private void assertGitIdentity(RunGitIdentitySettings.Identity expected) {
        var normalizer = fixtureContext.getBean(SettingsNormalizer.class);
        var workerName = workerSettings.findById(RunGitIdentitySettings.USERNAME_KEY).map(SystemSetting::getSettingValue).orElse(null);
        var workerEmail = workerSettings.findById(RunGitIdentitySettings.EMAIL_KEY).map(SystemSetting::getSettingValue).orElse(null);
        assertThat(new RunGitIdentitySettings.Identity(normalizer.normalizeLocalGitUsername(workerName),
                normalizer.normalizeLocalGitEmail(workerEmail))).isEqualTo(expected);
        assertThat(fixtureContext.getBean(RunGitIdentitySettings.class).runtimeGitIdentity()).isEqualTo(expected);
        var approval = fixtureContext.getBean(GateCommitIdentityResolver.class).resolveTechnical();
        assertThat(approval.authorName()).isEqualTo(expected.username()).isEqualTo(approval.committerName());
        assertThat(approval.authorEmail()).isEqualTo(expected.email()).isEqualTo(approval.committerEmail());
    }

    private void assertUnreadable(ExecutionSettingsSnapshotReader reader) {
        long revision = Long.parseLong(workerSettings.findById(WorkerExecutionSettings.REVISION_KEY).orElseThrow().getSettingValue());
        assertThatThrownBy(() -> reader.readAfter(-1))
                .isInstanceOfSatisfying(ExecutionSettingsSnapshotReader.UnreadableSnapshot.class,
                        error -> assertThat(error.revision()).isEqualTo(revision));
    }

    private void withQuotaSettings(String total, String assistant, String benchmark, Runnable check) {
        withRawSetting(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY, total, () ->
                withRawSetting(SettingsService.ASSISTANT_MAX_SESSIONS_KEY, assistant, () ->
                        withRawSetting(SettingsService.BENCHMARK_MAX_SESSIONS_KEY, benchmark, check)));
    }

    private void withRawSetting(String key, String value, Runnable check) {
        SystemSetting previous = workerSettings.findById(key).orElse(null);
        try {
            if (value == null) {
                jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key=?", key);
            } else {
                jdbcTemplate.update("""
                        MERGE INTO system_settings (setting_key, setting_value, updated_at, updated_by) KEY (setting_key)
                        VALUES (?, ?, CURRENT_TIMESTAMP, 'characterization-test')
                        """, key, value);
            }
            check.run();
        } finally {
            if (previous == null) {
                jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key=?", key);
            } else {
                jdbcTemplate.update("""
                        MERGE INTO system_settings (setting_key, setting_value, updated_at, updated_by) KEY (setting_key)
                        VALUES (?, ?, ?, ?)
                        """, key, previous.getSettingValue(), previous.getUpdatedAt().atOffset(ZoneOffset.UTC), previous.getUpdatedBy());
            }
        }
    }
}
