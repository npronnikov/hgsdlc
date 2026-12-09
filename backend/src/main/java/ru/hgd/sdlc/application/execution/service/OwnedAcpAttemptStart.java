package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.SessionRef;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.CheckpointService.PreparedCheckpoint;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Optional;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
public class OwnedAcpAttemptStart {
    private final AcpRuntimePort acp;
    private final NodeExecutionTxService transactions;
    private final OwnedRunWorkspacePreparation workspace;
    private final CheckpointService checkpoints;

    /** Called under the owner's per-Run writer registration. */
    public Optional<StartedTurn> execute(RunWork queued, AcpRuntimePort.NodeTurnRequest request) {
        return execute(queued, request.run(), request.execution(), () -> new PreparedInvocation(request, null, null));
    }

    public Optional<StartedTurn> execute(RunWork queued, RunEntity run, NodeExecutionEntity attempt,
            Supplier<PreparedInvocation> prepareInvocation) {
        var attemptCheckpoint = prepareAttempt(queued, run, attempt);
        return execute(attemptCheckpoint, prepareInvocation.get());
    }

    PreparedAttempt prepareAttempt(RunWork queued, RunEntity run, NodeExecutionEntity attempt) {
        if (!queued.runId().equals(run.getId()) || !queued.runId().equals(attempt.getRunId())
                || !queued.nodeId().equals(attempt.getNodeId()) || !"ai".equals(attempt.getNodeKind())) {
            throw new IllegalArgumentException("The prepared ACP request must match the attempt and Run");
        }
        workspace.requireInitialReady(queued);
        return new PreparedAttempt(queued, attempt, checkpoints.preparePreAttemptCheckpoint(run, attempt));
    }

    Optional<StartedTurn> execute(PreparedAttempt preparedAttempt, PreparedInvocation invocation) {
        var queued = preparedAttempt.queued();
        var attempt = preparedAttempt.attempt();
        var request = invocation.request();
        if (!queued.runId().equals(request.run().getId()) || !attempt.getId().equals(request.execution().getId())
                || !queued.nodeId().equals(request.node().getId())) {
            throw new IllegalArgumentException("The built ACP request must match the requested attempt");
        }
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), preparedAttempt.checkpoint(),
                invocation.clarificationBaseline());
        try (var prepared = acp.prepareNodeTurn(request)) {
            var model = prepared.modelSelection();
            var session = new SessionRef(prepared.sessionId(), model == null ? request.requestedModel() : model.requestedModel(),
                    model == null ? null : model.effectiveModel(), model == null ? null : model.selectionReason());
            var started = recordAndConfirm(queued, plan, session);
            if (started.isPresent() && invocation.traceStart() != null) {
                invocation.traceStart().run();
                started = transactions.findCommittedStart(queued, plan, session);
            }
            return started.map(work -> prompt(acp, prepared, work));
        }
    }

    static StartedTurn prompt(AcpRuntimePort acp, AcpPreparedTurn prepared, RunWork work) {
        long startedAt = System.nanoTime();
        try {
            AcpTurnResult result = acp.prompt(prepared);
            return new StartedTurn(work, result, System.nanoTime() - startedAt);
        } catch (AcpRuntimeException failure) {
            throw new PromptFailure(work, failure);
        }
    }

    private Optional<RunWork> recordAndConfirm(RunWork queued, AttemptPlan plan, SessionRef session) {
        try {
            if (!transactions.recordStart(queued, plan, session)) {
                return Optional.empty();
            }
        } catch (RuntimeException failure) {
            Optional<RunWork> committed;
            try {
                committed = transactions.findCommittedStart(queued, plan, session);
            } catch (RuntimeException readFailure) {
                failure.addSuppressed(readFailure);
                throw failure;
            }
            return Optional.of(committed.orElseThrow(() -> failure));
        }
        return transactions.findCommittedStart(queued, plan, session);
    }

    record PreparedAttempt(RunWork queued, NodeExecutionEntity attempt, PreparedCheckpoint checkpoint) {}

    public record PreparedInvocation(AcpRuntimePort.NodeTurnRequest request, String clarificationBaseline,
                                     Runnable traceStart) {}

    public record StartedTurn(RunWork work, AcpTurnResult result, long activeNanos) {}

    static final class PromptFailure extends RuntimeException {
        private final RunWork work;

        private PromptFailure(RunWork work, AcpRuntimeException failure) {
            super(failure);
            this.work = work;
        }

        RunWork work() {
            return work;
        }

        AcpRuntimeException error() {
            return (AcpRuntimeException) getCause();
        }
    }
}
