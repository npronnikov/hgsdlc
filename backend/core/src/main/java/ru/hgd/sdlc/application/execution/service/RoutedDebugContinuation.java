package ru.hgd.sdlc.application.execution.service;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.DebugContinuationCommands;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerDebugContinuation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;

import java.util.Objects;
import java.util.UUID;

public class RoutedDebugContinuation implements DebugContinuationCommands {
    private final AuthorizationService authorization;
    private final DebugContinuationRepository continuations;
    private final JsonPayloads json;
    private final RunOwnerDebugContinuation owner;
    private final DebugContinuationReceipts receipts;

    public RoutedDebugContinuation(AuthorizationService authorization, DebugContinuationRepository continuations,
            JsonPayloads json, RunOwnerDebugContinuation owner, DebugContinuationReceipts receipts) {
        this.authorization = authorization;
        this.continuations = continuations;
        this.json = json;
        this.owner = owner;
        this.receipts = receipts;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationOperation continueRun(UUID runId, String requestKey, UUID checkpointExecutionId,
            long expectedDraftVersion, long expectedRunVersion, User user, String credential) {
        requireRights(runId, user);
        DebugContinuationRequest.validate(requestKey, checkpointExecutionId);
        String body = DebugContinuationRequest.body(json, checkpointExecutionId, expectedDraftVersion, expectedRunVersion);
        var saved = continuations.findByRunIdAndRequestKey(runId, requestKey).orElse(null);
        if (saved != null) {
            DebugContinuationRequest.requireMatch(json, saved, body);
            if (saved.getStatus() == DebugContinuationStatus.COMMITTED) {
                return DebugContinuationOperation.from(saved);
            }
        }
        try {
            return owner.continueRun(runId, requestKey, checkpointExecutionId, expectedDraftVersion,
                    expectedRunVersion, credential);
        } catch (RunWorkerUnavailableException unavailable) {
            var accepted = receipts.readRequest(runId, requestKey).orElse(null);
            if (accepted == null || sameProgress(saved, accepted)) {
                throw unavailable;
            }
            DebugContinuationRequest.requireMatch(json, accepted, body);
            return DebugContinuationOperation.from(accepted);
        }
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationOperation retryRestore(UUID runId, UUID operationId, User user, String credential) {
        requireRights(runId, user);
        var saved = receipts.requireOperation(runId, operationId);
        if (saved.getStatus() == DebugContinuationStatus.COMMITTED) {
            return DebugContinuationOperation.from(saved);
        }
        try {
            return owner.retryRestore(runId, operationId, credential);
        } catch (RunWorkerUnavailableException unavailable) {
            var latest = receipts.readOperation(runId, operationId);
            if (sameProgress(saved, latest)) {
                throw unavailable;
            }
            return DebugContinuationOperation.from(latest);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public DebugContinuationEntity current(UUID runId, User user) {
        requireRights(runId, user);
        return continuations.findLatestByRunId(runId).orElse(null);
    }

    private void requireRights(UUID runId, User user) {
        authorization.requireRunOperate(runId, user);
        authorization.requireCatalogEdit(user);
    }

    private static boolean sameProgress(DebugContinuationEntity before, DebugContinuationEntity latest) {
        return before != null && before.getStatus() == latest.getStatus()
                && Objects.equals(before.getUpdatedAt(), latest.getUpdatedAt());
    }
}
