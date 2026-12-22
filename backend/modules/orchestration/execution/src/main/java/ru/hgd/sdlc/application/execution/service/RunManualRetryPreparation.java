package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.Set;

@Service
@RequiredArgsConstructor
public class RunManualRetryPreparation {
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionAuditEventRepository events;
    private final RuntimeRetryProperties runtimeRetryProperties;
    private final ExternalGateBindingService externalGateBindingService;
    private final RevisitWorkspaceService revisitWorkspaceService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;

    public NodeExecutionEntity requireRetryableExecution(RunEntity run) {
        var view = RuntimeViewMapper.run(run);
        String rejection = RunContinuationPolicy.retryRejection(view, retryableNodeErrorCodes());
        if (rejection != null) throw new ConflictException(rejection);
        var executions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId());
        var transition = events.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(run.getId(), "transition_applied");
        var failed = RunContinuationPolicy.failureSource(view, executions.stream().map(RuntimeViewMapper::node).toList(),
                transition.map(RuntimeViewMapper::audit).orElse(null));
        if (failed == null) throw new ConflictException("No failed node execution found for retry");
        if (!RunContinuationPolicy.retryCheckpointAvailable(view, failed)) {
            throw new ConflictException("Failed node checkpoint is unavailable for retry");
        }
        externalGateBindingService.validateRunAdaptersAvailable(run.getId());
        return executions.stream().filter(e -> failed.id().equals(e.getId())).findFirst().orElseThrow();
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
}
