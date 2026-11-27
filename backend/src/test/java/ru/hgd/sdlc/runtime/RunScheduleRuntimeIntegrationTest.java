package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    private Project project;
    private FlowVersion flow;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        settingsService.updateAllowParallelRuns(false, "test");
        project = createProject(repoUrl);
        flow = createPublishedFlow("schedule-runtime-flow", terminalOnlyFlowYaml("schedule-runtime-flow"), "complete");
    }

    @Test
    void startAnywayCanOverlapWhenGlobalPolicyAllowsIt() {
        settingsService.updateAllowParallelRuns(true, "test");
        RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.START_ANYWAY);
        RunEntity blocker = runRepository.save(activeRunForSchedule(schedule));

        dispatchJob.dispatchDueSchedules();

        RunScheduleEntity updated = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertNotNull(updated.getLastRunId());
        Assertions.assertNotEquals(blocker.getId(), updated.getLastRunId());
        Assertions.assertNull(updated.getLastLaunchErrorCode());
    }

    @ParameterizedTest
    @CsvSource({"SKIP,false", "SKIP,true", "QUEUE_ONE,false", "QUEUE_ONE,true", "START_ANYWAY,false", "START_ANYWAY,true"})
    void globalBranchConflictUsesScheduleStrategy(RunScheduleOverlapStrategy strategy, boolean otherSchedule) {
        settingsService.updateAllowParallelRuns(false, "test");
        UUID otherScheduleId = otherSchedule ? createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP).getId() : null;
        if (otherSchedule) {
            var other = runScheduleRepository.findById(otherScheduleId).orElseThrow();
            other.setStatus(RunScheduleStatus.PAUSED);
            runScheduleRepository.save(other);
        }
        RunScheduleEntity schedule = createActiveDueSchedule(strategy);
        // Use the effective repository branch, not the legacy schedule target_branch.
        schedule.setRepositoryBranchOverridesJson("{\"main\":\"release/test\"}");
        runScheduleRepository.save(schedule);
        RunEntity blocker = activeRunForSchedule(schedule);
        blocker.setScheduleId(otherScheduleId);
        blocker.setTargetBranch("release/test");
        blocker.setStatus(RunStatus.AWAITING_MERGE);
        runRepository.save(blocker);

        dispatchJob.dispatchDueSchedules();

        RunScheduleEntity updated = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertNull(updated.getLastRunId());
        Assertions.assertEquals(strategy == RunScheduleOverlapStrategy.QUEUE_ONE, updated.isQueueOnePending());
        if (strategy == RunScheduleOverlapStrategy.START_ANYWAY) {
            Assertions.assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", updated.getLastLaunchErrorCode());
            Assertions.assertTrue(updated.getLastLaunchErrorMessage().contains(blocker.getId().toString()));
            Assertions.assertTrue(updated.getLastLaunchErrorMessage().contains("awaiting_merge"));
            Assertions.assertTrue(updated.getLastLaunchErrorMessage().contains("release/test"));
        } else {
            Assertions.assertNull(updated.getLastLaunchErrorCode());
        }
        if (strategy == RunScheduleOverlapStrategy.QUEUE_ONE) {
            Assertions.assertTrue(updated.getNextFireAt().isAfter(schedule.getNextFireAt()));
        } else {
            Assertions.assertTrue(updated.getNextFireAt().isAfter(schedule.getNextFireAt()));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "SKIP,false,false", "SKIP,false,true", "SKIP,true,false", "SKIP,true,true",
            "QUEUE_ONE,false,false", "QUEUE_ONE,false,true", "QUEUE_ONE,true,false", "QUEUE_ONE,true,true",
            "START_ANYWAY,false,false", "START_ANYWAY,false,true", "START_ANYWAY,true,false", "START_ANYWAY,true,true"
    })
    void publishFailedRunDoesNotKeepScheduleFromLaunching(
            RunScheduleOverlapStrategy strategy, boolean allowParallel, boolean ownRun
    ) {
        settingsService.updateAllowParallelRuns(allowParallel, "test");
        RunScheduleEntity schedule = createActiveDueSchedule(strategy);
        RunEntity publishFailed = activeRunForSchedule(schedule);
        if (!ownRun) {
            publishFailed.setScheduleId(null);
        }
        publishFailed.setStatus(RunStatus.PUBLISH_FAILED);
        runRepository.save(publishFailed);
        // A schedule already held by the old rule keeps its pending window until the next dispatch.
        schedule.setLastRunId(publishFailed.getId());
        schedule.setLastRunStatus("publish_failed");
        schedule.setQueueOnePending(strategy == RunScheduleOverlapStrategy.QUEUE_ONE);
        runScheduleRepository.save(schedule);

        dispatchJob.dispatchDueSchedules();

        RunScheduleEntity updated = runScheduleRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertNotNull(updated.getLastRunId());
        Assertions.assertNotEquals(publishFailed.getId(), updated.getLastRunId());
        Assertions.assertNull(updated.getLastLaunchErrorCode());
        Assertions.assertFalse(updated.isQueueOnePending());
        Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM runs WHERE schedule_id = ? AND id <> ?",
                Integer.class, schedule.getId(), publishFailed.getId()));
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
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(now)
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

    protected RunScheduleEntity createActiveDueSchedule(RunScheduleOverlapStrategy overlapStrategy) {
        // PG хранит timestamp с точностью до микросекунд: на Linux Instant.now()
        // несёт наносекунды, после round-trip через БД хвост срезается и assertEquals
        // по in-memory vs прочитанному Instant падает (на macOS часы и так микросекундные,
        // поэтому локально не воспроизводится). Обрезаем до микросекунд осознанно.
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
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
