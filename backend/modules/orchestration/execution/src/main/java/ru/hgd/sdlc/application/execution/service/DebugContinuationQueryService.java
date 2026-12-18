package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowVersionQueries;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationQueryUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerDebugContinuation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;
import ru.hgd.sdlc.application.execution.support.DebugContinuationOptionsService;
import ru.hgd.sdlc.application.execution.support.DebugFlowCompatibilityService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class DebugContinuationQueryService implements ExecutionDebugContinuationQueryUseCase {
    private final FlowVersionQueries workflows;
    private final DebugFlowCompatibilityService compatibility;
    private final DebugContinuationOptionsService continuationOptions;
    private final DebugWorkerEpochService workers;
    private final RunAccess authorization;
    private final DebugContinuationRepository continuations;
    private RunOwnerDebugContinuation ownerRouting;
    private LocalDebugContinuationWorker localWorker;

    public DebugContinuationQueryService(FlowVersionQueries workflows, DebugFlowCompatibilityService compatibility,
            DebugContinuationOptionsService continuationOptions, DebugWorkerEpochService workers,
            RunAccess authorization, DebugContinuationRepository continuations) {
        this.workflows = workflows;
        this.compatibility = compatibility;
        this.continuationOptions = continuationOptions;
        this.workers = workers;
        this.authorization = authorization;
        this.continuations = continuations;
    }

    @Autowired(required = false)
    void setOwnerRouting(RunOwnerDebugContinuation ownerRouting) {
        this.ownerRouting = ownerRouting;
    }

    @Autowired(required = false)
    void setLocalWorker(LocalDebugContinuationWorker localWorker) {
        this.localWorker = localWorker;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationOptionsResult options(UUID runId, String nodeId, String credential, User actor) {
        var run = authorization.requireRunOperate(runId, actor);
        authorization.requireCatalogEdit(actor);
        if (ownerRouting != null) {
            return ownerRouting.options(runId, nodeId, credential);
        }
        if (localWorker != null) {
            localWorker.requireOwnedRun(run.getId());
        }
        return options(run, nodeId);
    }

    @Override
    public DebugContinuationOptionsResult optionsForOperation(UUID runId, String nodeId, User actor) {
        var run = authorization.requireRunOperate(runId, actor);
        authorization.requireCatalogEdit(actor);
        return options(run, nodeId);
    }

    @Override
    public Context contextForView(UUID runId, String nodeId, User actor) {
        var run = authorization.requireRunView(runId, actor);
        authorization.requireCatalogView(actor);
        var options = options(run, nodeId);
        var operation = continuations.findLatestByRunId(runId).map(DebugContinuationOperation::from).orElse(null);
        return new Context(options, operation);
    }

    private DebugContinuationOptionsResult options(RunEntity run, String nodeId) {
        Long draftVersion = workflows.findFirstByCanonicalName(run.getFlowCanonicalName())
                .map(flow -> flow.getResourceVersion()).orElse(run.getCatalogSnapshotJson() == null ? null : 0L);
        boolean compatible = true;
        String reason = null;
        List<String> changedPaths = List.of();
        try {
            compatibility.check(run, draftVersion == null ? -1 : draftVersion);
        } catch (ValidationException | NotFoundException ex) {
            compatible = false;
            reason = safeCompatibilityReason(ex.getMessage());
            if ("FLOW_CHANGED_NEW_RUN_REQUIRED".equals(ex.getMessage())
                    && ex instanceof ValidationException validation && validation.getErrors() != null) {
                changedPaths = validation.getErrors();
            }
        }
        List<DebugContinuationOptionsResult.Attempt> attempts = null;
        if (nodeId != null && !nodeId.isBlank()) {
            boolean quiescent = workers.isQuiescent(run.getId());
            if (reason == null) {
                reason = continuationOptions.runUnavailableReason(run, quiescent);
            }
            final String unavailableReason = compatible ? null : reason;
            attempts = continuationOptions.options(run, nodeId, quiescent).stream()
                    .map(option -> new DebugContinuationOptionsResult.Attempt(option.nodeExecutionId(),
                            option.attemptNo(), option.status().name(), option.startedAt(), option.preAttemptSha(),
                            unavailableReason == null && option.available(),
                            unavailableReason == null ? option.reason() : unavailableReason))
                    .toList();
        }
        return new DebugContinuationOptionsResult(compatible, reason, changedPaths, draftVersion,
                run.getResourceVersion(), attempts);
    }

    private String safeCompatibilityReason(String message) {
        return switch (message == null ? "" : message) {
            case "FLOW_CHANGED_NEW_RUN_REQUIRED", "FLOW_DRAFT_VERSION_CHANGED",
                    "FLOW_DRAFT_NOT_EDITABLE", "DEBUG_FLOW_BASELINE_MISSING" -> message;
            default -> "FLOW_COMPATIBILITY_CHECK_FAILED";
        };
    }
}
