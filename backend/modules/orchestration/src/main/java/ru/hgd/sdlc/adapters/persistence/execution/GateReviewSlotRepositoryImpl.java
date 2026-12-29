package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class GateReviewSlotRepositoryImpl implements GateReviewSlotRepository {
    private final GateReviewSlotJpaRepository repository;

    public GateReviewSlotRepositoryImpl(GateReviewSlotJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PendingReviewer> findPendingReviewersByGateId(UUID gateId) {
        return repository.findPendingReviewersByGateId(gateId);
    }

    @Override
    public List<GateReviewSlotEntity> findByCycleId(UUID cycleId) {
        return repository.findByReviewCycleIdOrderByReviewerRoleAsc(cycleId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<GateReviewSlotEntity> findByIdForUpdate(UUID id) {
        return repository.findByIdForUpdate(id);
    }

    @Override
    public GateReviewSlotEntity save(GateReviewSlotEntity entity) {
        return repository.save(entity);
    }
}
