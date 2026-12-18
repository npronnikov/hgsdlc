package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.port.in.RunAttemptContextQueries;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionNodeExecutionRepository extends RunAttemptContextQueries {
    Optional<NodeExecutionEntity> findById(UUID id);

    List<NodeExecutionEntity> findByRunIdAndIdIn(UUID runId, Collection<UUID> ids);

    NodeExecutionEntity save(NodeExecutionEntity execution);

    boolean incrementResourceVersion(UUID executionId, long expectedResourceVersion);

    List<NodeExecutionEntity> saveAll(List<NodeExecutionEntity> executions);

    List<NodeExecutionEntity> findByRunIdAndNodeIdOrderByAttemptNoDesc(UUID runId, String nodeId);

    Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
            UUID runId,
            String nodeId
    );
    Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndStatusAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
            UUID runId,
            String nodeId,
            NodeExecutionStatus status
    );

    boolean existsByRunIdAndAgentSessionId(UUID runId, String agentSessionId);

    Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
            UUID runId,
            String nodeId,
            NodeExecutionStatus status
    );

    Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
            UUID runId,
            String nodeId,
            NodeExecutionStatus status
    );

    int countByRunIdAndNodeIdAndStatus(UUID runId, String nodeId, NodeExecutionStatus status);

    List<NodeExecutionEntity> findByRunIdOrderByStartedAtAsc(UUID runId);

    List<NodeExecutionEntity> findByRunIdAndStatusInOrderByStartedAtDesc(UUID runId, List<NodeExecutionStatus> statuses);

    List<NodeExecutionEntity> findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
            UUID runId,
            String nodeKind,
            NodeExecutionStatus status
    );

    Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndNodeKindAndStatusAndErrorCodeOrderByAttemptNoDesc(
            UUID runId,
            String nodeId,
            String nodeKind,
            NodeExecutionStatus status,
            String errorCode
    );

    void deleteByRunIdIn(Collection<UUID> runIds);
}
