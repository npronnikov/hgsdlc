package ru.hgd.sdlc.runtime;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

/**
 * Regression pin for the transaction-audit defect M1: createRun used to commit the run row
 * first and repo bindings / mcp snapshot in two follow-up transactions. A failure between
 * the commits left a CREATED run without bindings — permanently unstartable
 * (RunRepositoryWorkspaceService#repositoriesForRun throws) and blocking the branch under
 * allowParallelRuns=false. The canonical createRun now commits run + bindings + snapshot +
 * run_created audit in ONE REQUIRES_NEW transaction: a failing bindings save rolls everything
 * back, leaving no zombie run behind.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class CreateRunAtomicityIntegrationTest extends RuntimeIntegrationTestBase {

    @Autowired
    private RunStateTxService runStateTxService;

    @SpyBean
    private RunRepositoryRepository runRepositoryRepository;

    private UUID projectId;
    private UUID projectRepositoryId;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        org.mockito.Mockito.reset(runRepositoryRepository);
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

    private RunEntity createRun(UUID runId) {
        Instant now = Instant.parse("2026-09-24T10:00:00Z");
        return runStateTxService.createRun(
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
                null,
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
                "{\"version\":1}"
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
