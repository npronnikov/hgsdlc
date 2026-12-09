package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.domain.execution.GateReviewCycleEntity;

import java.util.Optional;
import java.util.UUID;

@Transactional
public class GateReviewCycleRepositoryImpl implements GateReviewCycleRepository {
    private final GateReviewCycleJpaRepository repository;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public GateReviewCycleRepositoryImpl(GateReviewCycleJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<GateReviewCycleEntity> findById(UUID id) { return repository.findById(id); }

    @Override
    public java.util.List<GateReviewCycleEntity> findUnanimousOutcomes() {
        return repository.findUnanimousOutcomes();
    }

    @Override
    public Optional<GateReviewCycleEntity> findByGateId(UUID gateId) {
        return repository.findByGateId(gateId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<GateReviewCycleEntity> findByIdForUpdate(UUID id) {
        return repository.findByIdForUpdate(id);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void advanceVersion(GateReviewCycleEntity cycle) {
        entityManager.lock(cycle, jakarta.persistence.LockModeType.PESSIMISTIC_FORCE_INCREMENT);
    }

    @Override
    public GateReviewCycleEntity save(GateReviewCycleEntity entity) {
        return repository.save(entity);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void flush() {
        repository.flush();
    }
}
