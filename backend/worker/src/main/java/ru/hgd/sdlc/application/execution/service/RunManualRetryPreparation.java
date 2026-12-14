package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class RunManualRetryPreparation {
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RuntimeRetryProperties runtimeRetryProperties;
    private final ExternalGateBindingService externalGateBindingService;
    private final RevisitWorkspaceService revisitWorkspaceService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;

    public NodeExecutionEntity requireRetryableExecution(RunEntity run) {
        if (RunStartFailure.isNonRecoverable(run.getErrorCode())) {
            throw new ConflictException("Run start failed; create a new Run instead of continuing it");
        }
        if (run.isBenchmarkProtected()) {
            throw new ConflictException("Protected benchmark Run cannot be retried");
        }
        if (run.isDebugMode()) {
            throw new ConflictException("DEBUG_CONTINUATION_REQUIRED");
        }
        if (run.getStatus() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleaned: node retry is unavailable, restart the whole flow instead");
        }
        if (!retryableNodeErrorCodes().contains(TextUtil.normalize(TextUtil.trimToNull(run.getErrorCode())))) {
            throw new ConflictException("Retry is not supported for error code: " + run.getErrorCode());
        }
        externalGateBindingService.validateRunAdaptersAvailable(run.getId());
        return findLatestRetryableFailedExecution(run, run.getErrorCode())
                .orElseThrow(() -> new ConflictException("No failed node execution found for retry"));
    }

    public void restoreWorkspace(RunEntity run, NodeExecutionEntity failedExecution) {
        RevisitWorkspaceService.RevisitWorkspaceResult workspaceResult = revisitWorkspaceService.rollbackFailedExecution(
                run, failedExecution.getId());
        if (workspaceResult.preAttemptSha() != null) {
            auditTxService.appendAudit(
                    run.getId(), failedExecution.getId(), null, "workspace_rollback_applied",
                    ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "target_node_id", failedExecution.getNodeId(),
                            "target_node_kind", failedExecution.getNodeKind(),
                            "pre_attempt_sha", workspaceResult.preAttemptSha(),
                            "checkpoint_ref", workspaceResult.checkpointRef(),
                            "invalidated_execution_ids", workspaceResult.invalidatedExecutionIds(),
                            "invalidated_node_ids", workspaceResult.invalidatedNodeIds())
            );
        }
    }

    private Set<String> retryableNodeErrorCodes() {
        return runtimeRetryProperties == null ? Set.of() : runtimeRetryProperties.retryableNodeErrorCodeSet();
    }

    private Optional<NodeExecutionEntity> findLatestRetryableFailedExecution(RunEntity run, String errorCode) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId());
        NodeExecutionEntity terminalFallback = null;
        for (int i = executions.size() - 1; i >= 0; i--) {
            NodeExecutionEntity execution = executions.get(i);
            if (execution.getStatus() != NodeExecutionStatus.FAILED) {
                continue;
            }
            if (run.usesPerAttemptCheckpoints() && !Boolean.TRUE.equals(execution.getCurrentLine())) {
                continue;
            }
            if (errorCode != null && !errorCode.equals(execution.getErrorCode())) {
                continue;
            }
            if (run.usesPerAttemptCheckpoints()) {
                if (terminalFallback == null) {
                    terminalFallback = execution;
                }
                if (!java.util.Objects.equals(run.getCurrentNodeId(), execution.getNodeId())) {
                    continue;
                }
            }
            return Optional.of(execution);
        }
        if (run.usesPerAttemptCheckpoints() && isCurrentNodeTerminal(run)) {
            return Optional.ofNullable(terminalFallback);
        }
        return Optional.empty();
    }

    private boolean isCurrentNodeTerminal(RunEntity run) {
        Object nodesValue = jsonPayloads.parseMap(run.getFlowSnapshotJson()).get("nodes");
        if (!(nodesValue instanceof List<?> nodes)) {
            return false;
        }
        for (Object nodeValue : nodes) {
            if (!(nodeValue instanceof java.util.Map<?, ?> node)
                    || !java.util.Objects.equals(run.getCurrentNodeId(), node.get("id"))) {
                continue;
            }
            Object kind = node.get("node_kind");
            if (kind == null) kind = node.get("type");
            return NodeKind.TERMINAL.equals(TextUtil.normalize(kind == null ? null : kind.toString()));
        }
        return false;
    }
}
