package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.PreparedCheckpoint;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.FrozenDebugContinuation;
import ru.hgd.sdlc.application.execution.support.DebugFlowCompatibilityService;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class DebugContinuationServiceTest extends RuntimeIntegrationTestBase {
    @Autowired DebugContinuationTxService continuationTx;
    @Autowired DebugContinuationRepository continuations;
    @Autowired ExecutionRunRepository runs;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired WorkerRegistrationSession worker;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired NodeExecutionTxService nodeTx;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
    }

    @Test
    void overlayChangesOnlyAiFieldsInCurrentRuntimeSnapshot() throws Exception {
        String snapshot = "{\"coding_agent\":\"codex\",\"nodes\":["
                + "{\"id\":\"A\",\"type\":\"ai\",\"instruction\":\"old\",\"model\":\"m\",\"skill_refs\":[\"old-skill\"]},"
                + "{\"id\":\"B\",\"type\":\"command\",\"instruction\":\"do not change\"}]}";
        String result = DebugContinuationService.overlayAiEdits(new ObjectMapper(), snapshot,
                Map.of("A", new DebugFlowCompatibilityService.AiEdits("new", List.of("new-skill"), List.of("sub"))));
        var tree = new ObjectMapper().readTree(result);
        assertEquals("new", tree.path("nodes").get(0).path("instruction").asText());
        assertEquals("m", tree.path("nodes").get(0).path("model").asText());
        assertEquals("new-skill", tree.path("nodes").get(0).path("skill_refs").get(0).asText());
        assertEquals("sub", tree.path("nodes").get(0).path("subagent_refs").get(0).asText());
        assertEquals("do not change", tree.path("nodes").get(1).path("instruction").asText());
    }

    @Test
    void commitExcludesOnlySuffixAndStartsNewWorkerEpoch() {
        RunEntity run = run();
        NodeExecutionEntity first = attempt(run.getId(), "A", "ai", 1);
        NodeExecutionEntity beforeAnchor = attempt(run.getId(), "B", "ai", 1);
        NodeExecutionEntity anchor = attempt(run.getId(), "A", "ai", 2);
        NodeExecutionEntity afterAnchor = attempt(run.getId(), "C", "command", 1);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        long version = runs.findById(run.getId()).orElseThrow().getResourceVersion();
        DebugContinuationEntity operation = continuationTx.prepare(work(run.getId()), RunStatus.FAILED, run.getId(), "test-key", anchor.getId(),
                4, version, frozen(anchor, version, "new snapshot"));

        continuationTx.commit(work(run.getId()), RunStatus.FAILED, run.getId(), operation.getId(), anchor.getId(), "tester");

        assertTrue(executions.findById(first.getId()).orElseThrow().getCurrentLine());
        assertTrue(executions.findById(beforeAnchor.getId()).orElseThrow().getCurrentLine());
        assertFalse(executions.findById(anchor.getId()).orElseThrow().getCurrentLine());
        assertFalse(executions.findById(afterAnchor.getId()).orElseThrow().getCurrentLine());
        RunEntity resumed = runs.findById(run.getId()).orElseThrow();
        assertEquals(RunStatus.QUEUED, resumed.getStatus());
        assertEquals("A", resumed.getCurrentNodeId());
        assertEquals("new snapshot", resumed.getFlowSnapshotJson());
        assertEquals(1, resumed.getDebugContinuationEpoch());
        assertTrue(resumed.isDebugNewSessionPending());
        assertEquals(DebugContinuationStatus.NEEDS_DISPATCH,
                continuations.findByIdAndRunId(operation.getId(), run.getId()).orElseThrow().getStatus());
        assertEquals(1L, continuations.findByIdAndRunId(operation.getId(), run.getId())
                .orElseThrow().getDispatchEpoch());
        assertThrows(ConflictException.class, () -> continuationTx.requireNoPendingIntent(run.getId()));
        assertDoesNotThrow(() -> continuationTx.requireNoPendingGitRestore(run.getId()));
        ConflictException secondIntent = assertThrows(ConflictException.class,
                () -> continuationTx.prepare(work(run.getId()), RunStatus.QUEUED, run.getId(), "second-key", anchor.getId(), 4,
                        resumed.getResourceVersion(), "payload"));
        assertEquals("DEBUG_CONTINUATION_PENDING", secondIntent.getMessage());

        RunWork queued = work(run.getId());
        UUID nextAttempt = UUID.randomUUID();
        assertTrue(nodeTx.recordStart(queued, new NodeExecutionTxService.AttemptPlan(nextAttempt, "ai", 3, checkpoint()),
                new NodeExecutionTxService.SessionRef("new-session", null, null, "debug_continuation")));
        assertFalse(nodeTx.recordStart(queued, new NodeExecutionTxService.AttemptPlan(nextAttempt, "ai", 3, checkpoint()),
                new NodeExecutionTxService.SessionRef("new-session", null, null, "debug_continuation")));
        assertEquals(DebugContinuationStatus.COMMITTED,
                continuations.findByIdAndRunId(operation.getId(), run.getId()).orElseThrow().getStatus());
        assertFalse(runs.findById(run.getId()).orElseThrow().isDebugNewSessionPending());
        assertEquals("new-session", executions.findById(nextAttempt).orElseThrow().getAgentSessionId());
    }

    @Test
    void pendingIntentBlocksOtherRequestKeys() {
        RunEntity run = run();
        NodeExecutionEntity anchor = attempt(run.getId(), "A", "ai", 1);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        continuationTx.prepare(work(run.getId()), RunStatus.FAILED, run.getId(), "first", anchor.getId(), 4,
                runs.findById(run.getId()).orElseThrow().getResourceVersion(), "payload");
        long version = runs.findById(run.getId()).orElseThrow().getResourceVersion();
        assertThrows(ConflictException.class, () -> continuationTx.prepare(work(run.getId()), RunStatus.FAILED, run.getId(), "second",
                anchor.getId(), 4, version, "payload"));
    }

    @Test
    void databaseMutationAfterIntentPreventsLineCommit() {
        RunEntity run = run();
        NodeExecutionEntity anchor = attempt(run.getId(), "A", "ai", 1);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        long version = runs.findById(run.getId()).orElseThrow().getResourceVersion();
        DebugContinuationEntity operation = continuationTx.prepare(work(run.getId()), RunStatus.FAILED, run.getId(), "stale", anchor.getId(), 4,
                version, frozen(anchor, version, "new"));
        RunEntity changed = runs.findById(run.getId()).orElseThrow();
        changed.setErrorMessage("new external update");
        runs.save(changed);

        assertThrows(ConflictException.class,
                () -> continuationTx.commit(work(run.getId()), RunStatus.FAILED, run.getId(), operation.getId(), anchor.getId(), "tester"));
        assertTrue(executions.findById(anchor.getId()).orElseThrow().getCurrentLine());
        assertEquals(RunStatus.FAILED, runs.findById(run.getId()).orElseThrow().getStatus());
    }

    @Test
    void commandAttemptKeepsNewSessionPendingUntilFirstAiAttempt() {
        RunEntity run = run();
        run.setDebugNewSessionPending(true);
        run.setStatus(RunStatus.QUEUED);
        run.setCurrentNodeId("command");
        runs.save(run);
        UUID command = UUID.randomUUID();
        assertTrue(nodeTx.recordStart(work(run.getId()),
                new NodeExecutionTxService.AttemptPlan(command, "command", 1, checkpoint()), null));
        assertTrue(runs.findById(run.getId()).orElseThrow().isDebugNewSessionPending());
        NodeExecutionEntity completed = executions.findById(command).orElseThrow();
        completed.setStatus(NodeExecutionStatus.SUCCEEDED);
        completed.setFinishedAt(Instant.now());
        executions.save(completed);
        RunEntity next = runs.findById(run.getId()).orElseThrow();
        next.setStatus(RunStatus.QUEUED);
        next.setCurrentNodeId("ai");
        runs.save(next);
        assertTrue(nodeTx.recordStart(work(run.getId()),
                new NodeExecutionTxService.AttemptPlan(UUID.randomUUID(), "ai", 1, checkpoint()),
                new NodeExecutionTxService.SessionRef("new-session", null, null, "debug_continuation")));
        assertFalse(runs.findById(run.getId()).orElseThrow().isDebugNewSessionPending());
    }

    @Test
    void restoreFailureCodeSurvivesReloadForRetryScreen() {
        RunEntity run = run();
        NodeExecutionEntity anchor = attempt(run.getId(), "A", "ai", 1);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        DebugContinuationEntity operation = continuationTx.prepare(work(run.getId()), RunStatus.FAILED, run.getId(), "failure-code", anchor.getId(),
                4, runs.findById(run.getId()).orElseThrow().getResourceVersion(), "payload");

        continuationTx.markNeedsRestore(work(run.getId()), RunStatus.FAILED, run.getId(), operation.getId(), "WORKSPACE_MISSING");

        assertEquals("WORKSPACE_MISSING", continuations.findByIdAndRunId(operation.getId(), run.getId())
                .orElseThrow().getFailureCode());
    }

    private RunEntity run() {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).projectId(createProject(initGitRemoteRepoOnce().toUri().toString()).getId())
                .targetBranch("main").flowCanonicalName("flow").flowSnapshotJson("old snapshot")
                .debugFlowBaselineJson("{}") .checkpointMode("PER_ATTEMPT")
                .launchSource(RunLaunchSource.FLOW_DEBUGGER).debugMode(true)
                .currentNodeId("A").featureRequest("test").status(RunStatus.RUNNING)
                .createdBy("tester").createdAt(Instant.now()).publishStatus(RunPublishStatus.PENDING).build();
        return persistOwnedRunFixture(run);
    }

    private RunWork work(UUID runId) {
        return queue.findOwnedRun(worker.identity(), runId).orElseThrow().fence();
    }

    private NodeExecutionEntity attempt(UUID runId, String node, String kind, int number) {
        Instant startedAt = Instant.now();
        return persistAttemptHistory(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId(node).nodeKind(kind).attemptNo(number).status(NodeExecutionStatus.SUCCEEDED)
                .currentLine(true).startedAt(startedAt).finishedAt(startedAt)
                .preAttemptSha("sha").checkpointRef("refs/checkpoint/" + UUID.randomUUID())
                .preAttemptCreatedAt(startedAt).build());
    }

    private PreparedCheckpoint checkpoint() {
        return new PreparedCheckpoint("sha", "refs/checkpoint/" + UUID.randomUUID(), Instant.now(),
                "checkpoint_created", List.of());
    }

    private String frozen(NodeExecutionEntity anchor, long version, String snapshot) {
        NodeExecutionEntity current = executions.findById(anchor.getId()).orElseThrow();
        var checkpoint = new RevisitCheckpoint(
                current.getId(), current.getResourceVersion(), current.getNodeId(),
                current.getPreAttemptSha(), current.getCheckpointRef(), List.of());
        var json = new ru.hgd.sdlc.application.execution.support.JsonPayloads(new ObjectMapper());
        return json.toJson(new FrozenDebugContinuation(checkpoint, snapshot,
                json.toJson(Map.of("expected_run_resource_version", version))));
    }
}
