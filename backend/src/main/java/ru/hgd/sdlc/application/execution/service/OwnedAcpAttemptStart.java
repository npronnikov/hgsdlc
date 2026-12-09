package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.SessionRef;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;

import java.util.Optional;

@Service
@RequiredArgsConstructor
public class OwnedAcpAttemptStart {
    private final AcpRuntimePort acp;
    private final NodeExecutionTxService transactions;
    private final OwnedRunWorkspacePreparation workspace;

    /** Called under the owner's per-Run writer registration, after preparing the pre-attempt checkpoint. */
    public Optional<StartedTurn> execute(RunWork queued, AttemptPlan plan, AcpRuntimePort.NodeTurnRequest request) {
        if (!queued.runId().equals(request.run().getId()) || !plan.attemptId().equals(request.execution().getId())
                || !queued.nodeId().equals(request.execution().getNodeId()) || plan.attemptNo() != request.execution().getAttemptNo()) {
            throw new IllegalArgumentException("The prepared ACP request must match the attempt and Run");
        }
        workspace.requireInitialReady(queued);
        try (var prepared = acp.prepareNodeTurn(request)) {
            var model = prepared.modelSelection();
            var session = new SessionRef(prepared.sessionId(), model == null ? request.requestedModel() : model.requestedModel(),
                    model == null ? null : model.effectiveModel(), model == null ? null : model.selectionReason());
            var started = recordAndConfirm(queued, plan, session);
            return started.map(work -> new StartedTurn(work, acp.prompt(prepared)));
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

    public record StartedTurn(RunWork work, AcpTurnResult result) {}
}
