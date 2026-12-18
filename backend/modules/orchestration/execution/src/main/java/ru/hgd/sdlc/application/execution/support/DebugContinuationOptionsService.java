package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.domain.execution.RunStartFailure;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class DebugContinuationOptionsService {
    private final ExecutionNodeExecutionRepository executions;
    private final ExecutionAuditEventRepository audits;
    private final RevisitWorkspaceService workspace;
    private final RunRepositoryRepository repositories;
    private final JsonPayloads jsonPayloads;

    public DebugContinuationOptionsService(ExecutionNodeExecutionRepository executions,
            ExecutionAuditEventRepository audits, RevisitWorkspaceService workspace,
            RunRepositoryRepository repositories, JsonPayloads jsonPayloads) {
        this.executions = executions;
        this.audits = audits;
        this.workspace = workspace;
        this.repositories = repositories;
        this.jsonPayloads = jsonPayloads;
    }

    /** The caller must pass worker quiescence observed for this run, including queued callbacks. */
    public List<AttemptOption> options(RunEntity run, String nodeId, boolean workerQuiescent) {
        Map<UUID, NodeExecutionEntity> byId = new HashMap<>();
        for (NodeExecutionEntity attempt : executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), nodeId)) {
            byId.put(attempt.getId(), attempt);
        }
        List<AttemptOption> result = new ArrayList<>();
        for (var event : audits.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                run.getId(), List.of("node_execution_started"), byId.keySet())) {
            NodeExecutionEntity attempt = byId.remove(event.getNodeExecutionId());
            if (attempt != null) {
                result.add(option(run, attempt, workerQuiescent));
            }
        }
        for (NodeExecutionEntity attempt : byId.values().stream()
                .sorted(Comparator.comparingInt(NodeExecutionEntity::getAttemptNo).thenComparing(NodeExecutionEntity::getId))
                .toList()) {
            result.add(new AttemptOption(attempt.getId(), attempt.getAttemptNo(), attempt.getStatus(),
                    attempt.getStartedAt(), attempt.getPreAttemptSha(), false, "START_EVENT_MISSING"));
        }
        return List.copyOf(result);
    }

    private AttemptOption option(RunEntity run, NodeExecutionEntity attempt, boolean workerQuiescent) {
        String reason = unavailableReason(run, attempt, workerQuiescent);
        return new AttemptOption(attempt.getId(), attempt.getAttemptNo(), attempt.getStatus(),
                attempt.getStartedAt(), attempt.getPreAttemptSha(), reason == null, reason);
    }

    private String unavailableReason(RunEntity run, NodeExecutionEntity attempt, boolean workerQuiescent) {
        String runReason = runUnavailableReason(run, workerQuiescent);
        if (runReason != null) {
            return runReason;
        }
        if (!Boolean.TRUE.equals(attempt.getCurrentLine())) {
            return "NOT_CURRENT_LINE";
        }
        if (TextUtil.trimToNull(attempt.getPreAttemptSha()) == null
                || TextUtil.trimToNull(attempt.getCheckpointRef()) == null) {
            return "CHECKPOINT_MISSING";
        }
        try {
            workspace.verifyCheckpointForOptions(run, attempt.getId());
            return null;
        } catch (ConflictException ex) {
            return ex.getMessage() != null && ex.getMessage().startsWith("WORKSPACE_MISSING")
                    ? "WORKSPACE_MISSING" : "CHECKPOINT_INVALID";
        } catch (NodeFailureException ex) {
            return "CHECKPOINT_INVALID";
        } catch (ValidationException ex) {
            return "CHECKPOINT_INVALID";
        }
    }

    /** Shared eligibility guard for GET options and the locked continuation command. */
    public String runUnavailableReason(RunEntity run, boolean workerQuiescent) {
        if (!run.isDebugMode() || run.getLaunchSource() != RunLaunchSource.FLOW_DEBUGGER
                || !run.usesPerAttemptCheckpoints() || run.getClearedAt() != null
                || RunStartFailure.isNonRecoverable(run.getErrorCode())) {
            return "RUN_NOT_ELIGIBLE";
        }
        if (run.getStatus() != RunStatus.FAILED && run.getStatus() != RunStatus.CRASHED
                && run.getStatus() != RunStatus.CANCELLED) {
            return "RUN_ACTIVE";
        }
        if (!workerQuiescent) {
            return "WORKER_ACTIVE";
        }
        if (run.getStatus() == RunStatus.CANCELLED) {
            String fromStatus = null;
            String requestedFrom = null;
            for (var event : audits.findByRunIdAndEventTypeInOrderBySequenceNoAsc(run.getId(),
                    List.of("publish_started", "publish_target_push_started",
                            AuditEvent.RUN_STOP_REQUESTED, AuditEvent.RUN_CANCELLED))) {
                if ("publish_started".equals(event.getEventType())
                        || "publish_target_push_started".equals(event.getEventType())) {
                    return "PUBLISH_ALREADY_STARTED";
                }
                boolean stopRequested = AuditEvent.RUN_STOP_REQUESTED.equals(event.getEventType());
                if (stopRequested || AuditEvent.RUN_CANCELLED.equals(event.getEventType())) {
                    Object recorded;
                    try {
                        recorded = jsonPayloads.parseMap(event.getPayloadJson()).get("from_status");
                    } catch (ValidationException ex) {
                        return "RUN_NOT_ELIGIBLE";
                    }
                    String previous = recorded instanceof String value ? value : null;
                    if (stopRequested) {
                        requestedFrom = previous;
                    } else {
                        // Owned Stop records the original phase when entering STOPPING.
                        fromStatus = "stopping".equals(previous) ? requestedFrom : previous;
                        requestedFrom = null;
                    }
                }
            }
            if (fromStatus == null || !List.of("running", "queued", "waiting_gate", "human_takeover",
                    "waiting_external_gate", "waiting_publish").contains(fromStatus)) {
                return "RUN_NOT_ELIGIBLE";
            }
            var selectedRepositories = repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId());
            if (selectedRepositories.isEmpty()) {
                return "RUN_NOT_ELIGIBLE";
            }
            if (selectedRepositories.stream()
                    .anyMatch(repository -> repository.getPushStatus() != RunPublishStatus.PENDING
                            && repository.getPushStatus() != RunPublishStatus.SKIPPED)) {
                return "PUBLISH_ALREADY_STARTED";
            }
        }
        return null;
    }

    public record AttemptOption(UUID nodeExecutionId, int attemptNo, NodeExecutionStatus status,
            Instant startedAt, String preAttemptSha, boolean available, String reason) {}
}
