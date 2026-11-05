package ru.hgd.sdlc.adapters.persistence.catalog.workflow;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class WorkflowRepositoryImpl implements WorkflowRepository {
    private final WorkflowJpaRepository repository;
    private final ru.hgd.sdlc.application.shared.conflict.ConcurrentInsertConflictClassifier conflictClassifier;
    public WorkflowRepositoryImpl(WorkflowJpaRepository repository,
            ru.hgd.sdlc.application.shared.conflict.ConcurrentInsertConflictClassifier conflictClassifier) {
        this.repository = repository;
        this.conflictClassifier = conflictClassifier;
    }
    @Override
    public Optional<FlowVersion> findFirstByCanonicalNameAndStatus(String canonicalName, FlowStatus status) {
        return repository.findFirstByCanonicalNameAndStatus(canonicalName, status);
    }
    @Override
    public Optional<FlowVersion> findFirstByCanonicalName(String canonicalName) {
        return repository.findFirstByCanonicalName(canonicalName);
    }
    @Override
    public Optional<FlowVersion> findFirstByFlowIdAndStatusOrderBySavedAtDesc(String flowId, FlowStatus status) {
        return repository.findFirstByFlowIdAndStatusOrderBySavedAtDesc(flowId, status);
    }
    @Override
    public Optional<FlowVersion> findFirstByFlowIdAndVersionOrderBySavedAtDesc(String flowId, String version) {
        return repository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version);
    }
    @Override
    public List<FlowVersion> findByFlowIdOrderBySavedAtDesc(String flowId) {
        return repository.findByFlowIdOrderBySavedAtDesc(flowId);
    }
    @Override
    public List<FlowVersion> findAllByOrderBySavedAtDesc() {
        return repository.findAllByOrderBySavedAtDesc();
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
        );
    }
    @Override
    public FlowVersion save(FlowVersion flowVersion) {
        try {
            return repository.saveAndFlush(flowVersion);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            // P01: конкурентный first-create того же canonical_name — известный
            // conflict 409; неизвестные integrity-сбои не маскируются.
            ConflictException conflict = conflictClassifier.asConflictIfConcurrentlyCreated(
                    () -> repository.findFirstByCanonicalName(flowVersion.getCanonicalName())
                            .filter(found -> !found.getId().equals(flowVersion.getId())),
                    "Flow version already exists (created concurrently): " + flowVersion.getCanonicalName());
            if (conflict != null) {
                throw conflict;
            }
            throw ex;
        }
    }
    @Override
    public FlowVersion saveAndFlush(FlowVersion flowVersion) {
        return repository.saveAndFlush(flowVersion);
    }
    @Override
    public void delete(FlowVersion flowVersion) {
        repository.delete(flowVersion);
    }
}
