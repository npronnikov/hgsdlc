package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunManualRetryTxService;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunManualRetry;
import ru.hgd.sdlc.application.execution.service.RunManualRetryPreparation;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OwnedRunManualRetryTest {
    private static final Instant STARTED = Instant.parse("2026-07-11T00:00:00Z");
    private final UUID runId = UUID.randomUUID();
    private final UUID incarnation = UUID.randomUUID();
    private final User actor = User.builder().id(UUID.randomUUID()).username("dev").build();
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final ExecutionNodeExecutionRepository attempts = mock(ExecutionNodeExecutionRepository.class);
    private final RevisitWorkspaceService workspace = mock(RevisitWorkspaceService.class);
    private final RunManualRetryTxService state = mock(RunManualRetryTxService.class);
    private final RunRecoveryTxService recovery = mock(RunRecoveryTxService.class);
    private final AuditTxService audit = mock(AuditTxService.class);
    private final RuntimeRetryProperties policy = new RuntimeRetryProperties();
    private OwnedRunManualRetry retry;

    @BeforeEach
    void setUp() {
        policy.setRetryableNodeErrorCodes(List.of("NODE_VALIDATION_FAILED", "AGENT_EXECUTION_FAILED",
                "AGENT_SESSION_RESUME_FAILED", "ACP_REQUEST_FAILED", "ACP_TIMEOUT", "NODE_SUMMARY_VALIDATION_FAILED",
                "MAX_LOOP_COUNT_EXCEEDED", "COMMAND_EXECUTION_FAILED"));
        var preparation = new RunManualRetryPreparation(attempts, mock(ExecutionAuditEventRepository.class),
                policy, mock(ExternalGateBindingService.class),
                workspace, audit, new JsonPayloads(new ObjectMapper().findAndRegisterModules()));
        IdentityPort identities = mock(IdentityPort.class);
        when(identities.resolveActorId(actor)).thenReturn(actor.getId().toString());
        retry = new OwnedRunManualRetry(mock(AuthorizationService.class), new RunWorkflowLockService(), runs,
                preparation, state, recovery, identities);
    }

    @ParameterizedTest
    @CsvSource({
            "AGENT_EXECUTION_FAILED, draft, ai, 3",
            "ACP_REQUEST_FAILED, draft, ai, 3",
            "COMMAND_EXECUTION_FAILED, check, command, 2",
            "NODE_SUMMARY_VALIDATION_FAILED, review, command, 4",
            "MAX_LOOP_COUNT_EXCEEDED, draft, ai, 5"
    })
    void retryRestoresTheFailedCheckpointAndQueuesTheOriginalNode(String code, String node, String kind, int attemptNo) {
        var run = failedRun(node, code);
        var failed = attempt(node, kind, attemptNo, code, true);
        assertRetries(run, failed, failed.getId(), List.of(failed));
    }

    @Test
    void perAttemptManualRetrySelectsActiveFailureOverNewerExcludedHistory() {
        var run = failedRun("draft", "AGENT_EXECUTION_FAILED");
        var active = attempt("draft", "ai", 2, run.getErrorCode(), true);
        var excluded = attempt("draft", "ai", 3, run.getErrorCode(), false);
        excluded.setStartedAt(STARTED.plusSeconds(1));
        assertRetries(run, active, excluded.getId(), List.of(active, excluded));
    }

    @Test
    void perAttemptManualRetrySelectsCurrentNodeWhenFailureStartTimesTie() {
        var run = failedRun("draft", "AGENT_EXECUTION_FAILED");
        var current = attempt("draft", "ai", 2, run.getErrorCode(), true);
        var earlierNode = attempt("review", "ai", 1, run.getErrorCode(), true);
        assertRetries(run, current, current.getId(), List.of(current, earlierNode));
    }

    @Test
    void retryRunUsesConfiguredRetryableNodeErrorCodes() {
        policy.setRetryableNodeErrorCodes(List.of("CUSTOM_RETRYABLE_TIMEOUT"));
        var run = failedRun("draft", "CUSTOM_RETRYABLE_TIMEOUT");
        var failed = attempt("draft", "ai", 6, run.getErrorCode(), true);
        assertRetries(run, failed, failed.getId(), List.of(failed));
    }

    @Test
    void retryRunNotFailedThrowsConflictException() {
        var run = RunEntity.builder().id(runId).currentNodeId("draft").status(RunStatus.RUNNING).build();
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        assertThrows(ConflictException.class, () -> retry.retry(work("draft", null), actor));
        verifyNoInteractions(state, workspace, recovery);
    }

    @Test
    void retryRunRejectsNonRetryableFailedRuns() {
        var run = failedRun("draft", "CHECKOUT_FAILED");
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        assertThrows(ConflictException.class, () -> retry.retry(work("draft", null), actor));
        verifyNoInteractions(state, workspace, recovery);
    }

    @Test
    void successfulRetryAndMissingCheckpointAreRejectedBeforeReservation() {
        var run = failedRun("draft", "AGENT_EXECUTION_FAILED");
        var failed = attempt("draft", "ai", 1, run.getErrorCode(), true);
        var success = attempt("draft", "ai", 2, run.getErrorCode(), true);
        success.setStatus(NodeExecutionStatus.SUCCEEDED);
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(attempts.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(failed, success));
        assertThrows(ConflictException.class, () -> retry.retry(work("draft", success.getId()), actor));
        failed.setCheckpointRef(" ");
        when(attempts.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(failed));
        assertThrows(ConflictException.class, () -> retry.retry(work("draft", failed.getId()), actor));
        verifyNoInteractions(state, workspace, recovery);
    }

    private void assertRetries(RunEntity failedRun, NodeExecutionEntity selected, UUID currentAttemptId,
            List<NodeExecutionEntity> history) {
        var work = work(failedRun.getCurrentNodeId(), currentAttemptId);
        var reserved = new RunWork(runId, work.workerId(), incarnation, work.resourceVersion() + 1,
                work.nodeId(), work.attemptId());
        var queued = RunEntity.builder().id(runId).status(RunStatus.QUEUED).currentNodeId(selected.getNodeId()).build();
        when(runs.findById(runId)).thenReturn(Optional.of(failedRun), Optional.of(queued));
        when(attempts.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(history);
        when(state.reserveOwnedManualRetry(work)).thenReturn(reserved);
        when(workspace.rollbackFailedExecution(failedRun, selected.getId())).thenReturn(
                new RevisitWorkspaceService.RevisitWorkspaceResult(selected.getPreAttemptSha(), selected.getCheckpointRef(),
                        List.of(), List.of()));

        var result = retry.retry(work, actor);

        assertEquals(RunStatus.QUEUED, result.getStatus());
        assertEquals(selected.getNodeId(), result.getCurrentNodeId());
        var operations = inOrder(state, workspace);
        operations.verify(state).reserveOwnedManualRetry(work);
        operations.verify(workspace).rollbackFailedExecution(failedRun, selected.getId());
        operations.verify(state).queueOwnedManualRetry(reserved, selected.getNodeId(), actor.getId().toString(),
                selected.getAttemptNo(), selected.getErrorCode(), selected.getId());
        verify(audit).appendAudit(eq(runId), eq(selected.getId()), isNull(), eq("workspace_rollback_applied"),
                eq(ActorType.SYSTEM), eq("runtime"), any());
        verifyNoInteractions(recovery);
    }

    private RunEntity failedRun(String node, String code) {
        return RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").currentNodeId(node)
                .status(RunStatus.FAILED).errorCode(code).build();
    }

    private NodeExecutionEntity attempt(String node, String kind, int number, String code, boolean current) {
        return NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(node).nodeKind(kind)
                .attemptNo(number).status(NodeExecutionStatus.FAILED).startedAt(STARTED).currentLine(current)
                .errorCode(code).preAttemptSha("a".repeat(40)).checkpointRef("refs/checkpoints/" + node + "/" + number).build();
    }

    private RunWork work(String node, UUID attemptId) {
        return new RunWork(runId, "worker-1", incarnation, 5, node, attemptId);
    }
}
