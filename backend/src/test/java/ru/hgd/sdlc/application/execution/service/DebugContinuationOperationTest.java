package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DebugContinuationOperationTest {
    private final AuthorizationService authorization = mock(AuthorizationService.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final DebugContinuationRepository continuations = mock(DebugContinuationRepository.class);
    private final DebugContinuationTxService tx = mock(DebugContinuationTxService.class);
    private final DebugContinuationOptionsService options = mock(DebugContinuationOptionsService.class);
    private final DebugFlowCompatibilityService compatibility = mock(DebugFlowCompatibilityService.class);
    private final RevisitWorkspaceService workspace = mock(RevisitWorkspaceService.class);
    private final DebugWorkerEpochService workers = mock(DebugWorkerEpochService.class);
    private final RuntimeCommandService runtime = mock(RuntimeCommandService.class);
    private final JsonPayloads json = new JsonPayloads(new ObjectMapper());
    private final DebugContinuationService service = new DebugContinuationService(authorization, runs,
            continuations, tx, options, compatibility, workspace, new RunWorkflowLockService(),
            workers, runtime, json, new ObjectMapper());
    private UUID runId;
    private UUID anchorId;
    private RunEntity run;
    private User user;
    private DebugContinuationEntity operation;

    @BeforeEach
    void setup() {
        runId = UUID.randomUUID();
        anchorId = UUID.randomUUID();
        run = RunEntity.builder().id(runId).status(RunStatus.FAILED)
                .debugMode(true).launchSource(RunLaunchSource.FLOW_DEBUGGER)
                .checkpointMode("PER_ATTEMPT").debugFlowBaselineJson("{}")
                .flowSnapshotJson("{\"nodes\":[{\"id\":\"A\",\"type\":\"ai\",\"instruction\":\"old\",\"model\":\"m\"}]}")
                .resourceVersion(7).build();
        user = User.builder().username("tester").build();
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(workers.isQuiescent(runId)).thenReturn(true);
        when(compatibility.check(run, 4)).thenReturn(new DebugFlowCompatibilityService.CompatibilityResult(
                4, Map.of("A", new DebugFlowCompatibilityService.AiEdits("new", List.of(), List.of()))));
        when(workspace.verifyCheckpoint(run, anchorId)).thenReturn(new RevisitWorkspaceService.RevisitCheckpoint(
                anchorId, 0, "A", "sha", "ref", List.of()));
        when(tx.prepare(eq(runId), eq("key"), eq(anchorId), eq(4L), eq(7L), anyString()))
                .thenAnswer(invocation -> {
                    operation = DebugContinuationEntity.builder().id(UUID.randomUUID()).runId(runId)
                            .requestKey("key").checkpointNodeExecutionId(anchorId).draftResourceVersion(4)
                            .frozenPayloadJson(invocation.getArgument(5)).status(DebugContinuationStatus.PREPARED)
                            .createdAt(Instant.now()).updatedAt(Instant.now()).build();
                    return operation;
                });
        when(continuations.findByIdAndRunId(any(), eq(runId)))
                .thenAnswer(invocation -> Optional.ofNullable(operation));
        when(tx.commit(eq(runId), any(), eq(anchorId), eq("tester"))).thenAnswer(invocation -> {
            run.setStatus(RunStatus.RUNNING);
            run.setDebugContinuationEpoch(1);
            operation.setStatus(DebugContinuationStatus.NEEDS_DISPATCH);
            operation.setDispatchEpoch(1L);
            return run;
        });
        when(tx.markDispatched(eq(runId), any())).thenAnswer(invocation -> {
            operation.setStatus(DebugContinuationStatus.COMMITTED);
            operation.setFailureCode(null);
            return operation;
        });
        when(tx.markDispatchRejected(eq(runId), any())).thenAnswer(invocation -> {
            operation.setFailureCode("DISPATCH_REJECTED");
            return operation;
        });
        when(runtime.tryDispatchContinuationStep(runId, 1)).thenReturn(true);
    }

    @Test
    void failedRestoreLeavesRunAndLineUntouchedAndMarksIntentForRetry() {
        doThrow(new ConflictException("injected Git failure")).when(workspace).restoreCheckpoint(eq(run), any());

        assertThrows(ConflictException.class, () -> service.continueRun(runId, "key", anchorId, 4, 7, user));

        verify(tx).markNeedsRestore(runId, operation.getId(), "RESTORE_FAILED");
        verify(tx, never()).commit(any(), any(), any(), any());
        verifyNoInteractions(runtime);
        assertEquals(RunStatus.FAILED, run.getStatus());
        assertTrue(run.getFlowSnapshotJson().contains("old"));
    }

    @Test
    void replayOfSameKeyUsesFrozenIntentWithoutCheckingDraftAgain() {
        service.continueRun(runId, "key", anchorId, 4, 7, user);
        operation.setStatus(DebugContinuationStatus.COMMITTED);
        when(continuations.findByRunIdAndRequestKey(runId, "key")).thenReturn(Optional.of(operation));

        service.continueRun(runId, "key", anchorId, 4, 7, user);

        verify(compatibility, times(1)).check(run, 4);
        verify(workspace, times(1)).restoreCheckpoint(eq(run), any());
        verify(runtime, times(1)).tryDispatchContinuationStep(runId, 1);
    }

    @Test
    void rejectedDispatchAfterCommitCanRetryWithoutRestoringCheckpointAgain() {
        when(runtime.tryDispatchContinuationStep(runId, 1)).thenReturn(false, true);

        DebugContinuationEntity first = service.continueRun(runId, "key", anchorId, 4, 7, user);
        assertEquals("DISPATCH_REJECTED", first.getFailureCode());
        assertEquals("NEEDS_DISPATCH", first.getStatus().name());

        service.retryRestore(runId, first.getId(), user);
        verify(workspace, times(1)).restoreCheckpoint(eq(run), any());
        verify(tx, times(1)).commit(runId, first.getId(), anchorId, "tester");
        verify(runtime, times(2)).tryDispatchContinuationStep(runId, 1);
    }

    @Test
    void sameKeyReplayRetriesRejectedDispatchWithoutRestoringCheckpointAgain() {
        when(runtime.tryDispatchContinuationStep(runId, 1)).thenReturn(false, true);
        DebugContinuationEntity first = service.continueRun(runId, "key", anchorId, 4, 7, user);
        when(continuations.findByRunIdAndRequestKey(runId, "key")).thenReturn(Optional.of(operation));

        DebugContinuationEntity replay = service.continueRun(runId, "key", anchorId, 4, 7, user);

        assertSame(first, replay);
        assertEquals(DebugContinuationStatus.COMMITTED, replay.getStatus());
        verify(workspace, times(1)).restoreCheckpoint(eq(run), any());
        verify(tx, times(1)).commit(runId, replay.getId(), anchorId, "tester");
        verify(runtime, times(2)).tryDispatchContinuationStep(runId, 1);
    }

    @Test
    void retryAfterAcceptedWorkerOrProgressDoesNotDispatchAgain() {
        when(runtime.tryDispatchContinuationStep(runId, 1)).thenReturn(false);
        DebugContinuationEntity pending = service.continueRun(runId, "key", anchorId, 4, 7, user);
        when(workers.isQuiescent(runId)).thenReturn(false);

        assertEquals(DebugContinuationStatus.COMMITTED,
                service.retryRestore(runId, pending.getId(), user).getStatus());
        verify(runtime, times(1)).tryDispatchContinuationStep(runId, 1);

        operation.setStatus(DebugContinuationStatus.NEEDS_DISPATCH);
        when(workers.isQuiescent(runId)).thenReturn(true);
        when(tx.hasWorkerProgress(runId, pending.getId())).thenReturn(true);
        assertEquals(DebugContinuationStatus.COMMITTED,
                service.retryRestore(runId, pending.getId(), user).getStatus());
        verify(runtime, times(1)).tryDispatchContinuationStep(runId, 1);
    }

    @Test
    void stalePendingOperationCannotDispatchAfterEpochAdvances() {
        when(runtime.tryDispatchContinuationStep(runId, 1)).thenReturn(false);
        DebugContinuationEntity pending = service.continueRun(runId, "key", anchorId, 4, 7, user);
        run.setDebugContinuationEpoch(2);

        ConflictException error = assertThrows(ConflictException.class,
                () -> service.retryRestore(runId, pending.getId(), user));

        assertEquals("CONTINUATION_NOT_RETRYABLE", error.getMessage());
        verify(runtime, times(1)).tryDispatchContinuationStep(runId, 1);
        verify(runtime, never()).tryDispatchContinuationStep(runId, 2);
    }

    @Test
    void crashedPendingRunWithoutWorkerProgressDoesNotPretendDispatchSucceeded() {
        when(runtime.tryDispatchContinuationStep(runId, 1)).thenReturn(false);
        DebugContinuationEntity pending = service.continueRun(runId, "key", anchorId, 4, 7, user);
        run.setStatus(RunStatus.CRASHED);

        ConflictException error = assertThrows(ConflictException.class,
                () -> service.retryRestore(runId, pending.getId(), user));

        assertEquals("CONTINUATION_NOT_RETRYABLE", error.getMessage());
        verify(tx, never()).markDispatched(runId, pending.getId());
        verify(runtime, times(1)).tryDispatchContinuationStep(runId, 1);
    }

    @Test
    void stoppedRunWaitsForWorkerQuiescenceBeforeFreezingGit() {
        run.setStatus(RunStatus.CANCELLED);
        when(workers.isQuiescent(runId)).thenReturn(false);
        when(options.runUnavailableReason(run, false)).thenReturn("WORKER_ACTIVE");

        ConflictException error = assertThrows(ConflictException.class,
                () -> service.continueRun(runId, "key", anchorId, 4, 7, user));

        assertEquals("WORKER_ACTIVE", error.getMessage());
        verifyNoInteractions(workspace);
        verify(compatibility, never()).check(any(), anyLong());
        verify(tx, never()).prepare(any(), any(), any(), anyLong(), anyLong(), any());
    }

    @Test
    void cancelledAfterPublicationStartedCannotCreateIntent() {
        run.setStatus(RunStatus.CANCELLED);
        when(options.runUnavailableReason(run, true)).thenReturn("PUBLISH_ALREADY_STARTED");

        ConflictException error = assertThrows(ConflictException.class,
                () -> service.continueRun(runId, "key", anchorId, 4, 7, user));

        assertEquals("PUBLISH_ALREADY_STARTED", error.getMessage());
        verifyNoInteractions(workspace);
        verify(tx, never()).prepare(any(), any(), any(), anyLong(), anyLong(), any());
    }

    @Test
    void restartRetryUsesFrozenCheckpointWithoutReadingChangedDraft() {
        var checkpoint = new RevisitWorkspaceService.RevisitCheckpoint(anchorId, 0, "A", "sha", "ref", List.of());
        operation = DebugContinuationEntity.builder().id(UUID.randomUUID()).runId(runId)
                .checkpointNodeExecutionId(anchorId).requestKey("key")
                .status(DebugContinuationStatus.NEEDS_RESTORE)
                .frozenPayloadJson(json.toJson(new DebugContinuationService.FrozenPayload(checkpoint,
                        "frozen snapshot", "{}"))).build();

        service.retryRestore(runId, operation.getId(), user);

        verify(workspace).restoreCheckpoint(run, checkpoint);
        verify(tx).commit(runId, operation.getId(), anchorId, "tester");
        verifyNoInteractions(compatibility);
    }

    @Test
    void databaseCommitFailureAfterRestoreKeepsIntentRetryable() {
        doThrow(new ConflictException("CONTINUATION_STATE_CHANGED")).when(tx)
                .commit(eq(runId), any(), eq(anchorId), eq("tester"));

        assertThrows(ConflictException.class,
                () -> service.continueRun(runId, "key", anchorId, 4, 7, user));

        verify(workspace).restoreCheckpoint(eq(run), any());
        verify(tx).markNeedsRestore(runId, operation.getId(), "RESTORE_FAILED");
        verifyNoInteractions(runtime);
    }

    @Test
    void sameRequestKeySurvivesDifferentJsonFieldOrderAfterRestart() {
        var checkpoint = new RevisitWorkspaceService.RevisitCheckpoint(anchorId, 0, "A", "sha", "ref", List.of());
        String reorderedBody = "{ \"expected_run_resource_version\": 7, "
                + "\"expected_draft_resource_version\": 4, "
                + "\"checkpoint_node_execution_id\": \"" + anchorId + "\" }";
        operation = DebugContinuationEntity.builder().id(UUID.randomUUID()).runId(runId)
                .checkpointNodeExecutionId(anchorId).requestKey("key")
                .status(DebugContinuationStatus.COMMITTED)
                .frozenPayloadJson(json.toJson(new DebugContinuationService.FrozenPayload(checkpoint,
                        "frozen snapshot", reorderedBody))).build();
        when(continuations.findByRunIdAndRequestKey(runId, "key")).thenReturn(Optional.of(operation));

        assertSame(operation, service.continueRun(runId, "key", anchorId, 4, 7, user));
        verifyNoInteractions(workspace);
    }
}
