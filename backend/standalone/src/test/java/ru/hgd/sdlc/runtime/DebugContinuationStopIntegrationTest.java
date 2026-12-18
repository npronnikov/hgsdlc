package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.support.DebugContinuationOptionsService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.domain.execution.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class DebugContinuationStopIntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired ExecutionRunRepository runs;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired ExecutionAuditEventRepository audits;
    @Autowired RunRepositoryRepository repositories;
    @Autowired DebugContinuationRepository continuations;
    @Autowired ExecutionCancelUseCase cancellation;
    @Autowired OwnedRunStopFinalizer finalizer;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired WorkerRegistrationSession worker;
    @SpyBean OwnedRunDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        doNothing().when(dispatcher).wake(any(UUID.class));
    }

    @Test
    void stopDuringAiCommandGateOrWaitingPublishKeepsPreviousCheckpointSelectableAfterQuiescence() {
        for (StopCase scenario : List.of(
                new StopCase(RunStatus.RUNNING, "ai", NodeExecutionStatus.RUNNING),
                new StopCase(RunStatus.RUNNING, "command", NodeExecutionStatus.RUNNING),
                new StopCase(RunStatus.WAITING_GATE, "human_approval", NodeExecutionStatus.WAITING_GATE),
                new StopCase(RunStatus.WAITING_PUBLISH, null, null))) {
            RunEntity run = run();
            NodeExecutionEntity checkpoint = attempt(run.getId(), "A", "ai", 1);
            checkpoint.setStatus(NodeExecutionStatus.SUCCEEDED);
            checkpoint.setPreAttemptSha("sha");
            checkpoint.setCheckpointRef("ref");
            executions.save(checkpoint);
            if (scenario.nodeKind() != null) {
                NodeExecutionEntity current = attempt(run.getId(), "current",
                        scenario.nodeKind(), 1);
                current.setStatus(scenario.executionStatus());
                executions.save(current);
            }
            RunEntity currentRun = runs.findById(run.getId()).orElseThrow();
            currentRun.setStatus(scenario.runStatus());
            runs.save(currentRun);
            cancellation.cancelRun(run.getId(), null);
            assertEquals(RunStatus.STOPPING, runs.findById(run.getId()).orElseThrow().getStatus());
            assertTrue(finalizer.finishStop(queue.findOwnedRun(worker.identity(), run.getId()).orElseThrow().fence()));
            RunEntity stopped = runs.findById(run.getId()).orElseThrow();
            RevisitWorkspaceService workspace = mock(RevisitWorkspaceService.class);
            DebugContinuationOptionsService options = new DebugContinuationOptionsService(executions, audits,
                    workspace, repositories, new JsonPayloads(new ObjectMapper()));

            assertEquals(RunStatus.CANCELLED, stopped.getStatus(), scenario.toString());
            assertEquals("WORKER_ACTIVE", options.runUnavailableReason(stopped, false), scenario.toString());
            assertNull(options.runUnavailableReason(stopped, true), scenario.toString());
            assertTrue(options.options(stopped, "A", true).getFirst().available(), scenario.toString());
            verify(workspace).verifyCheckpointForOptions(stopped, checkpoint.getId());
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
                () -> cancellation.cancelRun(run.getId(), null)).getMessage());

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
                    () -> cancellation.cancelRun(run.getId(), null)).getMessage());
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

        cancellation.cancelRun(run.getId(), null);
        assertTrue(finalizer.finishStop(queue.findOwnedRun(worker.identity(), run.getId()).orElseThrow().fence()));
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
                    .checkpointNodeExecutionId(attempt(runId, "A", "ai", 1).getId()).draftResourceVersion(1)
                    .frozenPayloadJson("{}").status(status)
                    .createdAt(Instant.now()).updatedAt(Instant.now()).build());

            assertEquals("DEBUG_CONTINUATION_PENDING", assertThrows(ConflictException.class,
                    () -> cancellation.cancelRun(runId, null)).getMessage());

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
        RunEntity run = persistOwnedRunFixture(RunEntity.builder().id(runId).projectId(createProject(initGitRemoteRepoOnce().toUri().toString()).getId())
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

    private NodeExecutionEntity attempt(UUID runId, String node, String kind, int number) {
        return persistAttemptHistory(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId(node).nodeKind(kind).attemptNo(number).status(NodeExecutionStatus.RUNNING)
                .currentLine(true).startedAt(Instant.now()).build());
    }

    private record StopCase(RunStatus runStatus, String nodeKind, NodeExecutionStatus executionStatus) {}
}
