package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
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
@ActiveProfiles("test")
class DebugContinuationServiceTest {
    @Autowired DebugContinuationTxService continuationTx;
    @Autowired DebugContinuationRepository continuations;
    @Autowired ExecutionRunRepository runs;
    @Autowired ExecutionAuditEventRepository audits;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired NodeExecutionTxService nodeTx;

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
        NodeExecutionEntity first = nodeTx.createNodeExecution(run.getId(), "A", "ai", 1);
        NodeExecutionEntity beforeAnchor = nodeTx.createNodeExecution(run.getId(), "B", "ai", 1);
        NodeExecutionEntity anchor = nodeTx.createNodeExecution(run.getId(), "A", "ai", 2);
        NodeExecutionEntity afterAnchor = nodeTx.createNodeExecution(run.getId(), "C", "command", 1);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        long version = runs.findById(run.getId()).orElseThrow().getResourceVersion();
        DebugContinuationEntity operation = continuationTx.prepare(run.getId(), "test-key", anchor.getId(),
                4, version, frozen(anchor, version, "new snapshot"));

        continuationTx.commit(run.getId(), operation.getId(), anchor.getId(), "tester");

        assertTrue(executions.findById(first.getId()).orElseThrow().getCurrentLine());
        assertTrue(executions.findById(beforeAnchor.getId()).orElseThrow().getCurrentLine());
        assertFalse(executions.findById(anchor.getId()).orElseThrow().getCurrentLine());
        assertFalse(executions.findById(afterAnchor.getId()).orElseThrow().getCurrentLine());
        RunEntity resumed = runs.findById(run.getId()).orElseThrow();
        assertEquals(RunStatus.RUNNING, resumed.getStatus());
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
                () -> continuationTx.prepare(run.getId(), "second-key", anchor.getId(), 4,
                        resumed.getResourceVersion(), "payload"));
        assertEquals("DEBUG_CONTINUATION_PENDING", secondIntent.getMessage());
        assertFalse(continuationTx.hasWorkerProgress(run.getId(), operation.getId()));
        continuationTx.markDispatched(run.getId(), operation.getId());
        assertEquals(DebugContinuationStatus.COMMITTED,
                continuations.findByIdAndRunId(operation.getId(), run.getId()).orElseThrow().getStatus());
        assertTrue(continuationTx.reopenUnstartedDispatch(run.getId()));
        assertEquals(DebugContinuationStatus.NEEDS_DISPATCH,
                continuations.findByIdAndRunId(operation.getId(), run.getId()).orElseThrow().getStatus());
        assertEquals("DISPATCH_RETRY_REQUIRED",
                continuations.findByIdAndRunId(operation.getId(), run.getId()).orElseThrow().getFailureCode());
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .eventType(AuditEvent.RUN_CRASHED).eventTime(Instant.now())
                .actorType(ActorType.SYSTEM).actorId("runtime").payloadJson("{}").build());
        assertFalse(continuationTx.hasWorkerProgress(run.getId(), operation.getId()));
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .eventType("node_execution_started").eventTime(Instant.now())
                .actorType(ActorType.SYSTEM).actorId("runtime").payloadJson("{}").build());
        assertTrue(continuationTx.hasWorkerProgress(run.getId(), operation.getId()));
        continuationTx.markDispatched(run.getId(), operation.getId());
        assertFalse(continuationTx.reopenUnstartedDispatch(run.getId()));
        assertEquals(DebugContinuationStatus.COMMITTED,
                continuations.findByIdAndRunId(operation.getId(), run.getId()).orElseThrow().getStatus());
    }

    @Test
    void pendingIntentBlocksOtherRequestKeys() {
        RunEntity run = run();
        NodeExecutionEntity anchor = nodeTx.createNodeExecution(run.getId(), "A", "ai", 1);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        continuationTx.prepare(run.getId(), "first", anchor.getId(), 4,
                runs.findById(run.getId()).orElseThrow().getResourceVersion(), "payload");
        long version = runs.findById(run.getId()).orElseThrow().getResourceVersion();
        assertThrows(ConflictException.class, () -> continuationTx.prepare(run.getId(), "second",
                anchor.getId(), 4, version, "payload"));
    }

    @Test
    void databaseMutationAfterIntentPreventsLineCommit() {
        RunEntity run = run();
        NodeExecutionEntity anchor = nodeTx.createNodeExecution(run.getId(), "A", "ai", 1);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        long version = runs.findById(run.getId()).orElseThrow().getResourceVersion();
        DebugContinuationEntity operation = continuationTx.prepare(run.getId(), "stale", anchor.getId(), 4,
                version, frozen(anchor, version, "new"));
        RunEntity changed = runs.findById(run.getId()).orElseThrow();
        changed.setErrorMessage("new external update");
        runs.save(changed);

        assertThrows(ConflictException.class,
                () -> continuationTx.commit(run.getId(), operation.getId(), anchor.getId(), "tester"));
        assertTrue(executions.findById(anchor.getId()).orElseThrow().getCurrentLine());
        assertEquals(RunStatus.FAILED, runs.findById(run.getId()).orElseThrow().getStatus());
    }

    @Test
    void commandAttemptKeepsNewSessionPendingUntilFirstAiAttempt() {
        RunEntity run = run();
        run.setDebugNewSessionPending(true);
        runs.save(run);
        nodeTx.createNodeExecution(run.getId(), "command", "command", 1);
        assertTrue(runs.findById(run.getId()).orElseThrow().isDebugNewSessionPending());
        nodeTx.createNodeExecution(run.getId(), "ai", "ai", 1);
        assertFalse(runs.findById(run.getId()).orElseThrow().isDebugNewSessionPending());
    }

    @Test
    void restoreFailureCodeSurvivesReloadForRetryScreen() {
        RunEntity run = run();
        NodeExecutionEntity anchor = nodeTx.createNodeExecution(run.getId(), "A", "ai", 1);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        DebugContinuationEntity operation = continuationTx.prepare(run.getId(), "failure-code", anchor.getId(),
                4, runs.findById(run.getId()).orElseThrow().getResourceVersion(), "payload");

        continuationTx.markNeedsRestore(run.getId(), operation.getId(), "WORKSPACE_MISSING");

        assertEquals("WORKSPACE_MISSING", continuations.findByIdAndRunId(operation.getId(), run.getId())
                .orElseThrow().getFailureCode());
    }

    private RunEntity run() {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID())
                .targetBranch("main").flowCanonicalName("flow").flowSnapshotJson("old snapshot")
                .debugFlowBaselineJson("{}") .checkpointMode("PER_ATTEMPT")
                .launchSource(RunLaunchSource.FLOW_DEBUGGER).debugMode(true)
                .currentNodeId("A").featureRequest("test").status(RunStatus.RUNNING)
                .createdBy("tester").createdAt(Instant.now()).publishStatus(RunPublishStatus.PENDING).build();
        return runs.save(run);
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
