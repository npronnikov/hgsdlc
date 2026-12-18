package ru.hgd.sdlc.adapters.persistence.catalog.workflow;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class WorkflowRepositoryImpl implements WorkflowRepository {
    private final WorkflowJpaRepository repository;
    public WorkflowRepositoryImpl(WorkflowJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<FlowVersion> findFirstByCanonicalNameAndStatus(String canonicalName, FlowStatus status) {
        return repository.findFirstByCanonicalNameAndStatus(canonicalName, status).map(FlowVersionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<FlowVersion> findFirstByCanonicalName(String canonicalName) {
        return repository.findFirstByCanonicalName(canonicalName).map(FlowVersionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<FlowVersion> findFirstByFlowIdAndStatusOrderBySavedAtDesc(String flowId, FlowStatus status) {
        return repository.findFirstByFlowIdAndStatusOrderBySavedAtDesc(flowId, status).map(FlowVersionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<FlowVersion> findFirstByFlowIdAndVersionOrderBySavedAtDesc(String flowId, String version) {
        return repository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version).map(FlowVersionPersistenceEntity::toDomain);
    }
    @Override
    public List<FlowVersion> findByFlowIdOrderBySavedAtDesc(String flowId) {
        return repository.findByFlowIdOrderBySavedAtDesc(flowId).stream().map(FlowVersionPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<FlowVersion> findAllByOrderBySavedAtDesc() {
        return repository.findAllByOrderBySavedAtDesc().stream().map(FlowVersionPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<FlowVersion> queryLatestForCatalog(
            String search,
            String codingAgent,
            String teamCode,
            String scope,
            String platformCode,
            String flowKind,
            String riskLevel,
            String lifecycleStatus,
            String tag,
            String status,
            String version,
            Boolean hasDescription,
            Instant cursorSavedAt,
            UUID cursorId,
            int limit
    ) {
        return repository.queryLatestForCatalog(
                search,
                codingAgent,
                teamCode,
                scope,
                platformCode,
                flowKind,
                riskLevel,
                lifecycleStatus,
                tag,
                status,
                version,
                hasDescription,
                cursorSavedAt,
                cursorId,
                limit
        ).stream().map(FlowVersionPersistenceEntity::toDomain).toList();
    }
    @Override
    public FlowVersion save(FlowVersion flowVersion) {
        return repository.saveAndFlush(FlowVersionPersistenceEntity.fromDomain(flowVersion)).toDomain();
    }
    @Override
    public FlowVersion saveAndFlush(FlowVersion flowVersion) {
        return repository.saveAndFlush(FlowVersionPersistenceEntity.fromDomain(flowVersion)).toDomain();
    }
    @Override
    public void delete(FlowVersion flowVersion) {
        repository.delete(FlowVersionPersistenceEntity.fromDomain(flowVersion));
    }
}
