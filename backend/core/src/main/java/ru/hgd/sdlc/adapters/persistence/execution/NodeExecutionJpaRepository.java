package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface NodeExecutionJpaRepository extends JpaRepository<NodeExecutionEntity, UUID> {
    @Modifying(flushAutomatically = true)
    @Query("""
            update NodeExecutionEntity execution
            set execution.resourceVersion = execution.resourceVersion + 1
            where execution.id = :executionId
              and execution.resourceVersion = :expectedResourceVersion
            """)
    int incrementResourceVersion(
            @Param("executionId") UUID executionId,
            @Param("expectedResourceVersion") long expectedResourceVersion
    );

    Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(UUID runId, String nodeId);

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

    List<NodeExecutionEntity> findByRunIdOrderByStartedAtDesc(UUID runId, Pageable pageable);

    @Modifying
    @Query("delete from NodeExecutionEntity e where e.runId in :runIds")
    void deleteByRunIdIn(@Param("runIds") Collection<UUID> runIds);

    Optional<NodeExecutionEntity> findByIdAndRunId(UUID id, UUID runId);

    List<NodeExecutionEntity> findByRunIdAndIdIn(UUID runId, Collection<UUID> ids);

    List<NodeExecutionEntity> findByRunIdAndStatusInOrderByStartedAtDesc(
            UUID runId,
            List<NodeExecutionStatus> statuses
    );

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
}
