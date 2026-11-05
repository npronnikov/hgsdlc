package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class CurrentRunLineService {
    private static final String NODE_EXECUTION_STARTED = "node_execution_started";

    private final ExecutionNodeExecutionRepository executions;
    private final ExecutionAuditEventRepository auditEvents;

    public CurrentRunLineService(
            ExecutionNodeExecutionRepository executions,
            ExecutionAuditEventRepository auditEvents
    ) {
        this.executions = executions;
        this.auditEvents = auditEvents;
    }

    public Optional<NodeExecutionEntity> latestActiveSucceeded(UUID runId, String nodeId) {
        return executions.findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
                runId, nodeId, NodeExecutionStatus.SUCCEEDED);
    }

    public List<UUID> activeSuffixInclusive(UUID runId, UUID anchorExecutionId, UUID sourceExecutionId) {
        List<UUID> orderedIds = new ArrayList<>();
        boolean inSuffix = false;
        boolean reachedSource = false;
        for (AuditEventEntity event : auditEvents.findByRunIdOrderBySequenceNoAsc(runId)) {
            if (!NODE_EXECUTION_STARTED.equals(event.getEventType())) {
                continue;
            }
            UUID executionId = event.getNodeExecutionId();
            if (sourceExecutionId.equals(executionId) && !inSuffix && !anchorExecutionId.equals(sourceExecutionId)) {
                throw new ConflictException("Rework source precedes target execution");
            }
            if (anchorExecutionId.equals(executionId)) {
                inSuffix = true;
            }
            if (!inSuffix) {
                continue;
            }
            orderedIds.add(executionId);
            if (sourceExecutionId.equals(executionId)) {
                reachedSource = true;
                break;
            }
        }
        if (!reachedSource) {
            throw new ConflictException("Rework target or source has no start event in this run");
        }

        Map<UUID, NodeExecutionEntity> byId = new HashMap<>();
        for (NodeExecutionEntity execution : executions.findByRunIdAndIdIn(runId, new LinkedHashSet<>(orderedIds))) {
            byId.put(execution.getId(), execution);
        }
        requireActive(byId, anchorExecutionId);
        requireActive(byId, sourceExecutionId);

        List<UUID> suffix = new ArrayList<>();
        for (UUID executionId : orderedIds) {
            NodeExecutionEntity execution = byId.get(executionId);
            if (execution == null) {
                throw new ConflictException("Execution in current line is missing: " + executionId);
            }
            if (Boolean.TRUE.equals(execution.getCurrentLine())) {
                suffix.add(executionId);
            }
        }
        return List.copyOf(suffix);
    }

    public List<UUID> activeSuffixFromAnchor(UUID runId, UUID anchorExecutionId) {
        requireActive(runId, anchorExecutionId);
        List<UUID> orderedIds = new ArrayList<>();
        boolean inSuffix = false;
        for (AuditEventEntity event : auditEvents.findByRunIdOrderBySequenceNoAsc(runId)) {
            if (!NODE_EXECUTION_STARTED.equals(event.getEventType())) {
                continue;
            }
            UUID executionId = event.getNodeExecutionId();
            if (anchorExecutionId.equals(executionId)) {
                inSuffix = true;
            }
            if (inSuffix) {
                orderedIds.add(executionId);
            }
        }
        if (orderedIds.isEmpty()) {
            throw new ConflictException("Continuation anchor has no start event in this run");
        }
        Map<UUID, NodeExecutionEntity> byId = new HashMap<>();
        for (NodeExecutionEntity execution : executions.findByRunIdAndIdIn(runId, new LinkedHashSet<>(orderedIds))) {
            byId.put(execution.getId(), execution);
        }
        List<UUID> suffix = new ArrayList<>();
        for (UUID executionId : orderedIds) {
            NodeExecutionEntity execution = byId.get(executionId);
            if (execution == null) {
                throw new ConflictException("Execution in current line is missing: " + executionId);
            }
            if (Boolean.TRUE.equals(execution.getCurrentLine())) {
                suffix.add(executionId);
            }
        }
        return List.copyOf(suffix);
    }

    public List<UUID> failedRetrySuffix(UUID runId, UUID failedExecutionId) {
        NodeExecutionEntity execution = requireActive(runId, failedExecutionId);
        if (execution.getStatus() != NodeExecutionStatus.FAILED) {
            throw new ConflictException("Retry source is not a failed execution: " + failedExecutionId);
        }
        return List.of(failedExecutionId);
    }

    private NodeExecutionEntity requireActive(UUID runId, UUID executionId) {
        NodeExecutionEntity execution = executions.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new ConflictException("Execution is not in this run: " + executionId));
        if (!Boolean.TRUE.equals(execution.getCurrentLine())) {
            throw new ConflictException("Execution is not in the current line: " + executionId);
        }
        return execution;
    }

    private void requireActive(Map<UUID, NodeExecutionEntity> byId, UUID executionId) {
        NodeExecutionEntity execution = byId.get(executionId);
        if (execution == null) {
            throw new ConflictException("Execution is not in this run: " + executionId);
        }
        if (!Boolean.TRUE.equals(execution.getCurrentLine())) {
            throw new ConflictException("Execution is not in the current line: " + executionId);
        }
    }
}
