package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService.OwnedReply;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart.StartedTurn;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class OwnedAcpClarification {
    private final AiClarificationGateService gates;
    private final RunWorkerQueueRepository queue;
    private final AcpProcessLifecyclePort processes;
    private final AcpRuntimePort acp;

    /** Called under the owner's per-Run writer registration. */
    public Optional<StartedTurn> resume(RunWork work, UUID gateId,
            Function<OwnedReply, AcpRuntimePort.NodeTurnRequest> requestForReply) {
        return gates.readOwnedReply(work, gateId)
                .flatMap(reply -> resume(work, gateId, reply, requestForReply));
    }

    Optional<StartedTurn> resume(RunWork work, UUID gateId, OwnedReply reply,
            Function<OwnedReply, AcpRuntimePort.NodeTurnRequest> requestForReply) {
        // Managed stop throws if the previous process group has not exited.
        processes.stop(work.runId(), "replace ACP process for answered clarification");
        var request = requestForReply.apply(reply);
        validateRequest(work, reply, request);
        try (var prepared = acp.prepareNodeTurn(request)) {
            var claimed = claimAndConfirm(work, gateId, reply, prepared.sessionId());
            return claimed.map(current -> OwnedAcpAttemptStart.prompt(acp, prepared, current));
        }
    }

    private void validateRequest(RunWork work, OwnedReply reply, AcpRuntimePort.NodeTurnRequest request) {
        var turn = request.clarificationTurn();
        if (!work.runId().equals(request.run().getId()) || !work.attemptId().equals(request.execution().getId())
                || !work.nodeId().equals(request.node().getId())
                || request.sessionOperation() != AcpSessionOperation.LOAD_SESSION
                || !reply.sessionId().equals(request.sessionId())
                || turn == null || turn.turnNo() != reply.answer().answeredTurnNo() + 1
                || !reply.answer().reply().equals(turn.reply())) {
            throw new IllegalArgumentException("The prepared ACP request must match the answered clarification");
        }
    }

    private Optional<RunWork> claimAndConfirm(RunWork work, UUID gateId, OwnedReply reply, String sessionId) {
        try {
            if (gates.claimOwned(work, gateId, reply, sessionId).isEmpty()) {
                return Optional.empty();
            }
        } catch (RuntimeException failure) {
            Optional<RunWork> committed;
            try {
                committed = findClaimed(work);
            } catch (RuntimeException readFailure) {
                failure.addSuppressed(readFailure);
                throw failure;
            }
            return Optional.of(committed.orElseThrow(() -> failure));
        }
        return findClaimed(work);
    }

    private Optional<RunWork> findClaimed(RunWork work) {
        var owner = new Identity(work.workerId(), work.incarnationId());
        return queue.findOwnedRun(owner, work.runId())
                .filter(row -> row.status() == RunStatus.RUNNING)
                .map(RunWorkerQueueRepository.OwnedRun::fence)
                .filter(current -> current.resourceVersion() == work.resourceVersion() + 1
                        && work.nodeId().equals(current.nodeId()) && work.attemptId().equals(current.attemptId()));
    }
}
