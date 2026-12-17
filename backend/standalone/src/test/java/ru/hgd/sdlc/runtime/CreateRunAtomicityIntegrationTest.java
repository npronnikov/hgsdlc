package ru.hgd.sdlc.runtime;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

/**
 * Regression pin for the transaction-audit defect M1: createRun used to commit the run row
 * first and repo bindings / mcp snapshot in two follow-up transactions. A failure between
 * the commits left a CREATED run without bindings — permanently unstartable
 * (RunRepositoryWorkspaceService#repositoriesForRun throws) and blocking the branch under
 * allowParallelRuns=false. The canonical createRun now commits run + bindings + snapshot +
 * run_created audit in one transaction: a failing bindings save rolls everything
 * back, leaving no zombie run behind.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class CreateRunAtomicityIntegrationTest extends RuntimeIntegrationTestBase {

    @Autowired
    private RunStateTxService runStateTxService;

    @Autowired
    private RunCreationTxService runCreationTxService;

    @SpyBean
    private RunRepositoryRepository runRepositoryRepository;

    @SpyBean
    private ExternalGateBindingService externalGateBindingService;

    @Autowired
    private ExternalAdapterConfigService adapterConfigService;

    private UUID projectId;
    private UUID projectRepositoryId;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        org.mockito.Mockito.reset(runRepositoryRepository);
        org.mockito.Mockito.reset(externalGateBindingService);
        projectId = createProject("file:///unused.git").getId();
        projectRepositoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM project_repositories WHERE project_id = ?",
                UUID.class,
                projectId
        );
    }

    @Test
    void failingRepoBindingSaveLeavesNoRunRowAuditOrBindingsBehind() {
        UUID runId = UUID.randomUUID();
        org.mockito.Mockito.doThrow(new RuntimeException("simulated repo binding save failure"))
                .when(runRepositoryRepository).saveAll(org.mockito.ArgumentMatchers.anyList());

        Assertions.assertThrows(RuntimeException.class, () -> createRun(runId));

        Assertions.assertTrue(runRepository.findById(runId).isEmpty(), "run row must roll back together with bindings");
        Assertions.assertEquals(0L, auditEventRepository.countByRunId(runId), "run_created audit must roll back too");
        Assertions.assertEquals(0, countRunRepositories(runId), "no binding rows may survive the failed save");
    }

    @Test
    void successfulCreateRunCommitsRunBindingsSnapshotAndAuditTogether() {
        UUID runId = UUID.randomUUID();

        RunEntity run = createRun(runId);

        Assertions.assertEquals(RunStatus.CREATED, run.getStatus());
        Assertions.assertEquals("{\"version\":1}", run.getMcpSnapshotJson());
        RunEntity persisted = runRepository.findById(runId).orElseThrow();
        Assertions.assertEquals(RunStatus.CREATED, persisted.getStatus());
        Assertions.assertEquals("{\"version\":1}", persisted.getMcpSnapshotJson());
        Assertions.assertEquals(1, countRunRepositories(runId));
        Assertions.assertEquals(1L, auditEventRepository.countByRunId(runId));
    }

    @Test
    void failedExternalGateBindingRollsBackRunRepositoryBindingsAndAudit() {
        UUID runId = UUID.randomUUID();
        org.mockito.Mockito.doThrow(new IllegalStateException("binding failed"))
                .when(externalGateBindingService).bindForRun(
                        org.mockito.ArgumentMatchers.eq(runId),
                        org.mockito.ArgumentMatchers.isNull(),
                        org.mockito.ArgumentMatchers.anyMap());
        Assertions.assertThrows(IllegalStateException.class, () -> createRun(runId));
        Assertions.assertTrue(runRepository.findById(runId).isEmpty());
        Assertions.assertEquals(0, countRunRepositories(runId));
        Assertions.assertEquals(0L, auditEventRepository.countByRunId(runId));
    }

    @Test
    void concurrentCreateAndDeleteNeverLeavePartiallyBoundRun() throws Exception {
        String adapterId = adapterConfigService.create(new ExternalAdapterConfigService.CreateCommand(
                projectId, "jenkins", "CI", """
                connection:
                  baseUrl: https://jenkins.example.test
                  username: ci
                job:
                  path: check
                """, "test-token", true, ExternalGateCompletionMode.POLLING, null)).getId();
        FlowModel flow = FlowModel.builder().nodes(List.of(NodeModel.builder()
                .id("gate").nodeKind("external_gate").adapter(Map.of("type", "jenkins")).build())).build();
        UUID runId = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var create = pool.submit(() -> {
                start.await();
                try {
                    createRun(runId, flow, Map.of("gate", adapterId));
                    return true;
                } catch (ValidationException | ConflictException unavailableAdapter) {
                    return false;
                }
            });
            var delete = pool.submit(() -> {
                start.await();
                try {
                    adapterConfigService.delete(projectId, adapterId);
                    return true;
                } catch (ConflictException adapterInUse) {
                    return false;
                }
            });
            start.countDown();
            boolean created = create.get(15, TimeUnit.SECONDS);
            boolean deleted = delete.get(15, TimeUnit.SECONDS);
            Assertions.assertNotEquals(created, deleted);
            Assertions.assertEquals(created, runRepository.findById(runId).isPresent());
            Assertions.assertEquals(created ? 1 : 0, jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM run_external_gate_binding WHERE run_id = ?", Integer.class, runId));
        }
    }

    @Test
    void retryReservationIsVisibleUntilReleased() {
        UUID runId = UUID.randomUUID();
        RunEntity run = createRun(runId);
        run.setStatus(RunStatus.FAILED);
        runRepository.save(run);
        runStateTxService.reserveRunForManualAiRetry(runId);
        Assertions.assertNotNull(runRepository.findById(runId).orElseThrow().getExternalGateRetryReservedAt());
        runStateTxService.releaseRunRetryReservation(runId);
        Assertions.assertNull(runRepository.findById(runId).orElseThrow().getExternalGateRetryReservedAt());
    }

    private RunEntity createRun(UUID runId) {
        return createRun(runId, null, Map.of());
    }

    private RunEntity createRun(UUID runId, FlowModel flowModel, Map<String, String> choices) {
        Instant now = Instant.parse("2026-09-24T10:00:00Z");
        return runCreationTxService.createRun(
                runId,
                projectId,
                "main",
                "atomicity-flow@1.0",
                "{}",
                null,
                RunLaunchSource.RUN_CONSOLE,
                AiSessionMode.ISOLATED_ATTEMPT_SESSIONS,
                null,
                RunPublishMode.LOCAL,
                "run/" + runId,
                RunPublishStatus.PENDING,
                RunPublishStatus.SKIPPED,
                RunPublishStatus.SKIPPED,
                "start",
                "feature",
                null,
                null,
                "[]",
                "/tmp/workspace/runs/" + runId,
                "tester",
                now,
                RunGateMode.REQUIRE_ALL_GATES,
                false,
                null,
                null,
                List.of(RunRepositoryEntity.builder()
                        .id(UUID.randomUUID())
                        .runId(runId)
                        .projectRepositoryId(projectRepositoryId)
                        .alias("main")
                        .repoUrl("file:///unused.git")
                        .targetBranch("main")
                        .workBranch("run/" + runId)
                        .selectionOrder(0)
                        .publishStatus(RunPublishStatus.PENDING)
                        .pushStatus(RunPublishStatus.SKIPPED)
                        .prStatus(RunPublishStatus.SKIPPED)
                        .createdAt(now)
                        .updatedAt(now)
                        .build()),
                "{\"version\":1}",
                flowModel,
                choices,
                null,
                null,
                null,
                null
        );
    }

    private int countRunRepositories(UUID runId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM run_repositories WHERE run_id = ?",
                Integer.class,
                runId
        );
        return count == null ? 0 : count;
    }
}
