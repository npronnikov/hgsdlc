package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerFailureSnapshot;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotStates;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static ru.hgd.sdlc.application.execution.support.FailureSnapshotStates.eligible;
import static ru.hgd.sdlc.application.execution.support.FailureSnapshotStates.ensureLocalSnapshotRetained;
import static ru.hgd.sdlc.application.execution.support.FailureSnapshotStates.parse;
import static ru.hgd.sdlc.application.execution.support.FailureSnapshotStates.result;
import static ru.hgd.sdlc.application.execution.support.FailureSnapshotStates.validateRequestKey;

/** Routes owner work and recovers acknowledged results from durable receipts. */
@RequiredArgsConstructor
public class RoutedFailureSnapshots implements RunFailureSnapshotUseCase {
    private final ExecutionRunRepository runs;
    private final FailureSnapshotRepository operations;
    private final JsonPayloads json;
    private final RunOwnerFailureSnapshot ownerRouting;

    @Override
    public boolean isAvailable(RunView run, List<RepositoryView> repositories, String authorization) {
        return eligible(run, repositories) && ownerRouting.isAvailable(run.id(), authorization);
    }

    @Override
    public CaptureFailureSnapshotOutcome capture(UUID runId, String requestKey, String branch, String actorId, String authorization) {
        validateRequestKey(requestKey);
        String target = FailureSnapshotStates.targetBranch(runId, branch);
        var receipt = completedCapture(runId, requestKey, target);
        if (receipt.isPresent()) {
            return receipt.get();
        }
        try {
            return ownerRouting.capture(runId, requestKey, branch, authorization);
        } catch (RunWorkerUnavailableException unknown) {
            return completedCapture(runId, requestKey, target).orElseThrow(() -> unknown);
        }
    }

    @Override
    public FailureSnapshotResult retryPush(UUID runId, UUID operationId, String actorId, String authorization) {
        var operation = findOperation(runId, operationId);
        ensureLocalSnapshotRetained(json, operation);
        var receipt = completed(operation);
        if (receipt.isPresent()) {
            return receipt.get();
        }
        try {
            return ownerRouting.retryPush(runId, operationId, authorization);
        } catch (RunWorkerUnavailableException unknown) {
            return completed(findOperation(runId, operationId)).orElseThrow(() -> unknown);
        }
    }

    private FailureSnapshotOperationEntity findOperation(UUID runId, UUID operationId) {
        return operations.findByIdAndRunId(operationId, runId)
                .orElseThrow(() -> new NotFoundException("Failure snapshot operation not found"));
    }

    private Optional<CaptureFailureSnapshotOutcome> completedCapture(UUID runId, String requestKey, String target) {
        return operations.findByRunIdAndRequestKey(runId, requestKey).flatMap(operation -> {
            FailureSnapshotStates.requireSameBranch(operation, target);
            return completed(operation).map(CaptureFailureSnapshotOutcome::processed);
        });
    }

    private Optional<FailureSnapshotResult> completed(FailureSnapshotOperationEntity operation) {
        return operation.getStatus() == FailureSnapshotStatus.SUCCEEDED
                ? Optional.of(result(operation, parse(json, operation.getRepositoryStatesJson()))) : Optional.empty();
    }

    @Override
    public Optional<FailureSnapshotResult> findLatest(UUID runId) {
        getRun(runId);
        return operations.findLatestByRunId(runId)
                .map(operation -> result(operation, parse(json, operation.getRepositoryStatesJson())));
    }

    @Override
    public Optional<FailureSnapshotResult> findByRequest(UUID runId, String requestKey) {
        validateRequestKey(requestKey);
        getRun(runId);
        return operations.findByRunIdAndRequestKey(runId, requestKey)
                .map(operation -> result(operation, parse(json, operation.getRepositoryStatesJson())));
    }

    private RunEntity getRun(UUID runId) {
        return runs.findById(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }
}
