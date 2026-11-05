package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.adapters.persistence.execution.RunScheduleJpaRepository;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RunScheduleRuntimeIntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired
    private RunScheduleDispatchJob dispatchJob;
    @Autowired
    private RunScheduleJpaRepository runScheduleRepository;
    @Autowired
    private ru.hgd.sdlc.application.execution.service.RunScheduleService scheduleService;
    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.service.RunScheduleOutcomeTxService outcomeTxService;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private Project project;
    private FlowVersion flow;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        project = createProject(repoUrl);
        flow = createPublishedFlow("schedule-runtime-flow", terminalOnlyFlowYaml("schedule-runtime-flow"), "complete");
    }

    @Test
    void scheduledApprovalUsesRoleSnapshotWithoutPersonalAssignment() {
        flow = createPublishedFlow("schedule-review-flow", """
                id: schedule-review-flow
                version: "1.0"
                canonical_name: schedule-review-flow@1.0
                title: Scheduled Review
                description: Scheduled role review
                status: published
                start_node_id: review
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    assignee: DEV
                    reviewers: [QA]
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: complete
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                """, "review");
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        dispatchJob.dispatchDueSchedules();
        var run = runRepository.findFirstByScheduleIdOrderByCreatedAtDesc(schedule.getId()).orElseThrow();
        var gate = waitForGateStatus(run.getId(), java.time.Duration.ofSeconds(20),
                ru.hgd.sdlc.domain.execution.GateStatus.AWAITING_ASSIGNEE_DECISION);
        Assertions.assertEquals("DEV", gate.getAssigneeRole());
        Assertions.assertTrue(gate.getPayloadJson().contains("QA"));
        Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM gate_review_cycles WHERE gate_id=?", Integer.class, gate.getId()));
        Assertions.assertTrue(runRepository.findById(run.getId()).orElseThrow().getLaunchParamsJson()
                .contains("role_review_v1"));
    }

    @Test
    void activeDueScheduleCreatesRunAndStoresLastRunStatus() {
        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);

        dispatchJob.dispatchDueSchedules();

        RunEntity run = runRepository.findFirstByScheduleIdOrderByCreatedAtDesc(schedule.getId()).orElseThrow();
        Assertions.assertEquals(schedule.getId(), run.getScheduleId());
        Assertions.assertFalse(run.getLaunchParamsJson().contains("prCommitStrategy"));
        RunScheduleEntity updated = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertEquals(run.getId(), updated.getLastRunId());
        Assertions.assertNotNull(updated.getLastRunStatus());
        Assertions.assertNotNull(updated.getNextFireAt());
    }

    @Test
    void activeDueScheduleCreatesRunWithSelectedRepositories() {
        Instant now = Instant.now();
        jdbcTemplate.update(
                """
                INSERT INTO project_repositories (
                    id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
                )
                VALUES (?, ?, 'api', ?, 'develop', ?, ?, 0)
                """,
                UUID.randomUUID(),
                project.getId(),
                projectRepoUrl(project),
                now,
                now
        );

        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        schedule.setRepositoryAliasesJson("[\"api\"]");
        schedule.setFlowRepositoryAlias("api");
        schedule.setRepositoryBranchOverridesJson("{\"api\":\"release/api\"}");
        runScheduleRepository.save(schedule);

        dispatchJob.dispatchDueSchedules();

        RunEntity run = runRepository.findFirstByScheduleIdOrderByCreatedAtDesc(schedule.getId()).orElseThrow();
        var rows = jdbcTemplate.queryForList(
                "SELECT alias, target_branch, selection_order FROM run_repositories WHERE run_id = ? ORDER BY selection_order",
                run.getId()
        );
        Assertions.assertEquals(1, rows.size());
        Assertions.assertEquals("api", rows.getFirst().get("ALIAS"));
        Assertions.assertEquals("release/api", rows.getFirst().get("TARGET_BRANCH"));
        Assertions.assertEquals(0, ((Number) rows.getFirst().get("SELECTION_ORDER")).intValue());
    }

    @Test
    void startupAfterDowntimeDoesNotBackfillMissedWindows() {
        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        schedule.setNextFireAt(Instant.now().minus(3, ChronoUnit.DAYS));
        runScheduleRepository.save(schedule);

        dispatchJob.dispatchDueSchedules();

        RunScheduleEntity updated = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertTrue(updated.getNextFireAt().isAfter(Instant.now().minusSeconds(5)));
    }

    @Test
    void queueOneKeepsSinglePendingWindowWhileRunActive() {
        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        runRepository.save(activeRunForSchedule(schedule));

        dispatchJob.dispatchDueSchedules();
        dispatchJob.dispatchDueSchedules();

        RunScheduleEntity queued = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertTrue(queued.isQueueOnePending());

        RunEntity active = runRepository.findFirstByScheduleIdOrderByCreatedAtDesc(schedule.getId()).orElseThrow();
        active.setStatus(RunStatus.COMPLETED);
        active.setFinishedAt(Instant.now());
        runRepository.save(active);

        dispatchJob.dispatchDueSchedules();

        RunScheduleEntity updated = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertFalse(updated.isQueueOnePending());
        Assertions.assertTrue(runRepository.findFirstByScheduleIdOrderByCreatedAtDesc(schedule.getId()).isPresent());
    }


    // O01 (10.2/10.3): достоверный исход и персистентная safe-диагностика.

    @Test
    void failedBackgroundLaunchPersistsSafeDiagnosticsAndSuccessClearsThem() {
        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        UUID previousRunId = UUID.randomUUID();
        schedule.setLastRunId(previousRunId);
        schedule.setLastRunStatus("succeeded");
        runScheduleRepository.save(schedule);

        // отказ валидации до создания run (съехевший flow) — причина сохраняется
        schedule = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        schedule.setFlowCanonicalName("flow/that-does-not-exist@9.9");
        runScheduleRepository.save(schedule);
        dispatchJob.dispatchDueSchedules();

        RunScheduleEntity failed = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertEquals("failed_to_create", failed.getLastRunStatus());
        Assertions.assertNotNull(failed.getLastLaunchErrorCode());
        Assertions.assertNotNull(failed.getLastLaunchErrorJson());
        Assertions.assertTrue(failed.getLastLaunchErrorJson().contains("code"));
        // старый run не выдаётся за результат неудачной попытки
        Assertions.assertEquals(previousRunId, failed.getLastRunId());
        Assertions.assertTrue(runRepository.findFirstByScheduleIdOrderByCreatedAtDesc(schedule.getId()).isEmpty());

        // успешная попытка после исправления конфигурации очищает диагностику
        failed.setFlowCanonicalName(flow.getCanonicalName());
        failed.setNextFireAt(Instant.now().minusSeconds(30));
        runScheduleRepository.save(failed);
        dispatchJob.dispatchDueSchedules();

        RunScheduleEntity ok = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertNull(ok.getLastLaunchErrorCode());
        Assertions.assertNull(ok.getLastLaunchErrorJson());
        Assertions.assertNotNull(ok.getLastRunId());
        Assertions.assertNotEquals(previousRunId, ok.getLastRunId());
    }

    @Test
    void diagnosticsFailureDoesNotLaunchTheSameWindowAgain() {
        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.START_ANYWAY);
        Instant now = Instant.now();
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("diagnostics unavailable"))
                .doCallRealMethod().when(outcomeTxService)
                .record(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        scheduleService.dispatchDueSchedule(schedule.getId(), now);
        scheduleService.dispatchDueSchedule(schedule.getId(), now.plusSeconds(1));

        Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from runs where schedule_id = ?", Integer.class, schedule.getId()));
        Assertions.assertTrue(runScheduleRepository.findById(schedule.getId()).orElseThrow()
                .getNextFireAt().isAfter(now.plusSeconds(1)));
    }

    @Test
    void oldLaunchOutcomeDoesNotOverwriteConcurrentCronEdit() {
        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.START_ANYWAY);
        Instant editedNextFire = Instant.parse("2030-01-01T00:00:00Z");
        org.mockito.Mockito.doAnswer(invocation -> {
            var editTx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            editTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            editTx.executeWithoutResult(status -> {
                RunScheduleEntity edited = runScheduleRepository.findById(schedule.getId()).orElseThrow();
                edited.setCronExpr("0 0 0 * * *");
                edited.setNextFireAt(editedNextFire);
                runScheduleRepository.saveAndFlush(edited);
            });
            return invocation.callRealMethod();
        }).when(outcomeTxService).record(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        scheduleService.dispatchDueSchedule(schedule.getId(), Instant.now());

        RunScheduleEntity stored = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertEquals("0 0 0 * * *", stored.getCronExpr());
        Assertions.assertEquals(editedNextFire, stored.getNextFireAt());
        Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from runs where schedule_id = ?", Integer.class, schedule.getId()));
    }

    @Test
    void concurrentWindowClaimsRejectTheStaleVersionBeforeLaunch() {
        RunScheduleEntity first = createActiveDueSchedule(RunScheduleOverlapStrategy.START_ANYWAY);
        RunScheduleEntity stale = runScheduleRepository.findById(first.getId()).orElseThrow();
        Instant now = Instant.now();
        Instant next = now.plusSeconds(3600);
        outcomeTxService.advance(first, first.getNextFireAt(), next, false, now);

        Assertions.assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> outcomeTxService.advance(stale, stale.getNextFireAt(), next, false, now));
        Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from runs where schedule_id = ?", Integer.class, first.getId()));
    }

    @Test
    void oldOutcomeCannotRecreateADeletedSchedule() {
        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.START_ANYWAY);
        runScheduleRepository.deleteById(schedule.getId());

        Assertions.assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> outcomeTxService.record(schedule,
                        ru.hgd.sdlc.application.execution.result.ScheduleLaunchOutcome.created(
                                UUID.randomUUID(), "created"), Instant.now()));
        Assertions.assertFalse(runScheduleRepository.existsById(schedule.getId()));
    }
    private RunScheduleEntity createActiveDueSchedule(RunScheduleOverlapStrategy overlapStrategy) {
        Instant now = Instant.now();
        return runScheduleRepository.save(RunScheduleEntity.builder()
                .id(UUID.randomUUID())
                .projectId(project.getId())
                .flowCanonicalName(flow.getCanonicalName())
                .targetBranch("main")
                .featureRequest("Runtime schedule test")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .workBranch(null)
                .envJson("{}")
                .debugMode(false)
                .cronExpr("0 */30 * * * *")
                .timezone("UTC")
                .overlapStrategy(overlapStrategy)
                .status(RunScheduleStatus.ACTIVE)
                .queueOnePending(false)
                .nextFireAt(now.minusSeconds(30))
                .lastFireAt(null)
                .lastRunId(null)
                .lastRunStatus(null)
                .createdBy("test")
                .createdAt(now)
                .updatedAt(now)
                .build());
    }

    private RunEntity activeRunForSchedule(RunScheduleEntity schedule) {
        Instant now = Instant.now();
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(schedule.getProjectId())
                .targetBranch("main")
                .flowCanonicalName(schedule.getFlowCanonicalName())
                .flowSnapshotJson("{}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .workBranch("run/" + UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .currentNodeId("complete")
                .featureRequest("active")
                .scheduleId(schedule.getId())
                .scheduledFor(now.minusSeconds(30))
                .createdBy("test")
                .createdAt(now.minusSeconds(30))
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .skipGates(false)
                .debugMode(false)
                .build();
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Schedule runtime flow
                status: published
                start_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }
}
