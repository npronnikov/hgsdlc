package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class NodeExecutionRepositoryImpl implements ExecutionNodeExecutionRepository {
    private final NodeExecutionJpaRepository repository;
    private final RunChangeRecorder changes;

    public NodeExecutionRepositoryImpl(NodeExecutionJpaRepository repository, RunChangeRecorder changes) {
        this.repository = repository;
        this.changes = changes;
    }
    @Override
    public Optional<NodeExecutionEntity> findById(UUID id) {
        return repository.findById(id);
    }
    @Override
    public Optional<NodeExecutionEntity> findByIdAndRunId(UUID id, UUID runId) {
        return repository.findByIdAndRunId(id, runId);
    }
    @Override
    public List<NodeExecutionEntity> findByRunIdAndIdIn(UUID runId, Collection<UUID> ids) {
        return repository.findByRunIdAndIdIn(runId, ids);
    }
    @Override
    public NodeExecutionEntity save(NodeExecutionEntity execution) {
        return repository.save(execution);
    }
    @Override
    public boolean incrementResourceVersion(UUID executionId, long expectedResourceVersion) {
        boolean incremented = repository.incrementResourceVersion(executionId, expectedResourceVersion) == 1;
        if (incremented) {
            var runId = repository.findById(executionId).orElseThrow().getRunId();
            changes.record(runId, RunChangeKind.ATTEMPT_CHANGED);
        }
        return incremented;
    }
    @Override
    public List<NodeExecutionEntity> saveAll(List<NodeExecutionEntity> executions) {
        return repository.saveAll(executions);
    }
    @Override
    public Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(UUID runId, String nodeId) {
        return repository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, nodeId);
    }
    @Override
    public List<NodeExecutionEntity> findByRunIdAndNodeIdOrderByAttemptNoDesc(UUID runId, String nodeId) {
        return repository.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, nodeId);
    }
    @Override
    public Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
            UUID runId,
            String nodeId
    ) {
        return repository.findFirstByRunIdAndNodeIdAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(runId, nodeId);
    }
    @Override
    public Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndStatusAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
            UUID runId,
            String nodeId,
            NodeExecutionStatus status
    ) {
        return repository.findFirstByRunIdAndNodeIdAndStatusAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
                runId, nodeId, status
        );
    }
    @Override
    public boolean existsByRunIdAndAgentSessionId(UUID runId, String agentSessionId) {
        return repository.existsByRunIdAndAgentSessionId(runId, agentSessionId);
    }
    @Override
    public Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
            UUID runId,
            String nodeId,
            NodeExecutionStatus status
    ) {
        return repository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(runId, nodeId, status);
    }
    @Override
    public Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
            UUID runId,
            String nodeId,
            NodeExecutionStatus status
    ) {
        return repository.findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(runId, nodeId, status);
    }
    @Override
    public int countByRunIdAndNodeIdAndStatus(UUID runId, String nodeId, NodeExecutionStatus status) {
        return repository.countByRunIdAndNodeIdAndStatus(runId, nodeId, status);
    }
    @Override
    public List<NodeExecutionEntity> findByRunIdOrderByStartedAtAsc(UUID runId) {
        return repository.findByRunIdOrderByStartedAtAsc(runId);
    }

    @Override
    public List<NodeExecutionEntity> findRecentByRunIdOrderByStartedAtAsc(UUID runId, int limit) {
        List<NodeExecutionEntity> recent = new ArrayList<>(
                repository.findByRunIdOrderByStartedAtDesc(runId, PageRequest.ofSize(limit)));
        Collections.reverse(recent);
        return recent;
    }
    @Override
    public List<NodeExecutionEntity> findByRunIdAndStatusInOrderByStartedAtDesc(
            UUID runId,
            List<NodeExecutionStatus> statuses
    ) {
        return repository.findByRunIdAndStatusInOrderByStartedAtDesc(runId, statuses);
    }
    @Override
    public List<NodeExecutionEntity> findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
            UUID runId,
            String nodeKind,
            NodeExecutionStatus status
    ) {
        return repository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId,
                nodeKind,
                status
        );
    }
    @Override
    public Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdAndNodeKindAndStatusAndErrorCodeOrderByAttemptNoDesc(
            UUID runId,
            String nodeId,
            String nodeKind,
            NodeExecutionStatus status,
            String errorCode
    ) {
        return repository.findFirstByRunIdAndNodeIdAndNodeKindAndStatusAndErrorCodeOrderByAttemptNoDesc(
                runId,
                nodeId,
                nodeKind,
                status,
                errorCode
        );
    }

    @Override
    public void deleteByRunIdIn(Collection<UUID> runIds) {
        repository.deleteByRunIdIn(runIds);
    }
}
