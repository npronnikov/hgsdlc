package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.support.DebugContinuationOptionsService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.domain.execution.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@ActiveProfiles("test")
class DebugContinuationStopIntegrationTest {
    @Autowired ExecutionRunRepository runs;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired ExecutionAuditEventRepository audits;
    @Autowired RunRepositoryRepository repositories;
    @Autowired DebugContinuationRepository continuations;
    @Autowired NodeExecutionTxService nodeTx;
    @Autowired RunLifecycleService lifecycle;

    @Test
    void stopDuringAiCommandGateOrWaitingPublishKeepsPreviousCheckpointSelectableAfterQuiescence() {
        for (StopCase scenario : List.of(
                new StopCase(RunStatus.RUNNING, "ai", NodeExecutionStatus.RUNNING),
                new StopCase(RunStatus.RUNNING, "command", NodeExecutionStatus.RUNNING),
                new StopCase(RunStatus.WAITING_GATE, "human_approval", NodeExecutionStatus.WAITING_GATE),
                new StopCase(RunStatus.WAITING_PUBLISH, null, null))) {
            RunEntity run = run();
            NodeExecutionEntity checkpoint = nodeTx.createNodeExecution(run.getId(), "A", "ai", 1);
            checkpoint.setStatus(NodeExecutionStatus.SUCCEEDED);
            checkpoint.setPreAttemptSha("sha");
            checkpoint.setCheckpointRef("ref");
            executions.save(checkpoint);
            if (scenario.nodeKind() != null) {
                NodeExecutionEntity current = nodeTx.createNodeExecution(run.getId(), "current",
                        scenario.nodeKind(), 1);
                current.setStatus(scenario.executionStatus());
                executions.save(current);
            }
            RunEntity currentRun = runs.findById(run.getId()).orElseThrow();
            currentRun.setStatus(scenario.runStatus());
            runs.save(currentRun);
            lifecycle.cancelRun(run.getId(), null);
            RunEntity stopped = runs.findById(run.getId()).orElseThrow();
            RevisitWorkspaceService workspace = mock(RevisitWorkspaceService.class);
            when(workspace.verifyCheckpoint(eq(stopped), eq(checkpoint.getId())))
                    .thenReturn(new RevisitCheckpoint(checkpoint.getId(),
                            checkpoint.getResourceVersion(), "A", "sha", "ref", List.of()));
            DebugContinuationOptionsService options = new DebugContinuationOptionsService(executions, audits,
                    workspace, repositories, new JsonPayloads(new ObjectMapper()));

            assertEquals(RunStatus.CANCELLED, stopped.getStatus(), scenario.toString());
            assertEquals("WORKER_ACTIVE", options.runUnavailableReason(stopped, false), scenario.toString());
            assertNull(options.runUnavailableReason(stopped, true), scenario.toString());
            assertTrue(options.options(stopped, "A", true).getFirst().available(), scenario.toString());
        }
    }

    @Test
    void stopAfterPublishStartedIsRejectedBeforeCancellation() {
        RunEntity run = run();
        RunEntity current = runs.findById(run.getId()).orElseThrow();
        current.setStatus(RunStatus.WAITING_PUBLISH);
        runs.save(current);
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .eventType("publish_started").eventTime(Instant.now()).actorType(ActorType.SYSTEM)
                .actorId("runtime").build());

        assertEquals("PUBLISH_ALREADY_STARTED", assertThrows(ConflictException.class,
                () -> lifecycle.cancelRun(run.getId(), null)).getMessage());

        RunEntity stopped = runs.findById(run.getId()).orElseThrow();
        assertEquals(RunStatus.WAITING_PUBLISH, stopped.getStatus());
        assertEquals(RunPublishStatus.PENDING, stopped.getPublishStatus());
        assertFalse(audits.existsByRunIdAndEventType(run.getId(), "run_cancelled"));
    }

    @Test
    void stopAfterTargetPushStartedOrRepositoryPushRunningIsRejected() {
        for (boolean auditStarted : List.of(true, false)) {
            RunEntity run = run();
            run.setStatus(RunStatus.WAITING_PUBLISH);
            runs.save(run);
            if (auditStarted) {
                audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                        .eventType("publish_target_push_started").eventTime(Instant.now())
                        .actorType(ActorType.SYSTEM).actorId("runtime").build());
            } else {
                RunRepositoryEntity repository = repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())
                        .getFirst();
                repository.setPushStatus(RunPublishStatus.RUNNING);
                repositories.saveAll(List.of(repository));
            }

            assertEquals("PUBLISH_ALREADY_STARTED", assertThrows(ConflictException.class,
                    () -> lifecycle.cancelRun(run.getId(), null)).getMessage());
            assertEquals(RunStatus.WAITING_PUBLISH, runs.findById(run.getId()).orElseThrow().getStatus());
        }
    }

    @Test
    void ordinaryRunStopDuringPublishKeepsExistingBehavior() {
        RunEntity run = run();
        run.setDebugMode(false);
        run.setStatus(RunStatus.WAITING_PUBLISH);
        runs.save(run);
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .eventType("publish_started").eventTime(Instant.now()).actorType(ActorType.SYSTEM)
                .actorId("runtime").build());

        lifecycle.cancelRun(run.getId(), null);

        assertEquals(RunStatus.CANCELLED, runs.findById(run.getId()).orElseThrow().getStatus());
    }

    @Test
    void stopCannotChangeCrashedRunWithPendingContinuationIntent() {
        for (DebugContinuationStatus status : List.of(DebugContinuationStatus.PREPARED,
                DebugContinuationStatus.RESTORING, DebugContinuationStatus.NEEDS_RESTORE)) {
            RunEntity run = run();
            run.setStatus(RunStatus.CRASHED);
            run = runs.save(run);
            long version = run.getResourceVersion();
            UUID runId = run.getId();
            DebugContinuationEntity operation = continuations.save(DebugContinuationEntity.builder()
                    .id(UUID.randomUUID()).runId(runId).requestKey("pending-" + status)
                    .checkpointNodeExecutionId(UUID.randomUUID()).draftResourceVersion(1)
                    .frozenPayloadJson("{}").status(status)
                    .createdAt(Instant.now()).updatedAt(Instant.now()).build());

            assertEquals("DEBUG_CONTINUATION_PENDING", assertThrows(ConflictException.class,
                    () -> lifecycle.cancelRun(runId, null)).getMessage());

            RunEntity unchanged = runs.findById(runId).orElseThrow();
            assertEquals(RunStatus.CRASHED, unchanged.getStatus());
            assertEquals(version, unchanged.getResourceVersion());
            assertEquals(status, continuations.findByIdAndRunId(operation.getId(), runId)
                    .orElseThrow().getStatus());
            assertFalse(audits.existsByRunIdAndEventType(runId, "run_cancelled"));
        }
    }

    private RunEntity run() {
        UUID runId = UUID.randomUUID();
        RunEntity run = runs.save(RunEntity.builder().id(runId).projectId(UUID.randomUUID())
                .targetBranch("main").flowCanonicalName("flow").flowSnapshotJson("{}")
                .debugFlowBaselineJson("{}").checkpointMode("PER_ATTEMPT")
                .launchSource(RunLaunchSource.FLOW_DEBUGGER).debugMode(true)
                .currentNodeId("current").featureRequest("test").status(RunStatus.RUNNING)
                .createdBy("tester").createdAt(Instant.now()).publishStatus(RunPublishStatus.PENDING).build());
        repositories.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(runId)
                .alias("main").repoUrl("https://example.invalid/repo.git").targetBranch("main")
                .workBranch("work").createdAt(Instant.now()).updatedAt(Instant.now())
                .pushStatus(RunPublishStatus.PENDING).build()));
        return run;
    }

    private record StopCase(RunStatus runStatus, String nodeKind, NodeExecutionStatus executionStatus) {}
}
