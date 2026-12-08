package ru.hgd.sdlc.adapters.persistence.idempotency;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;

import java.util.Optional;
import java.util.UUID;
@Transactional
public class IdempotencyRepositoryImpl implements IdempotencyRepository {
    private final IdempotencyJpaRepository repository;
    public IdempotencyRepositoryImpl(IdempotencyJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<IdempotencyRecord> findById(UUID id) {
        return repository.findById(id);
    }
    @Override
    public Optional<IdempotencyRecord> findByIdempotencyKeyAndScope(String idempotencyKey, String scope) {
        return repository.findByIdempotencyKeyAndScope(idempotencyKey, scope);
    }
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reserveInCurrentTransaction(IdempotencyRecord reservation) {
        return repository.insertReservation(
                reservation.getId(),
                reservation.getIdempotencyKey(),
                reservation.getScope(),
                reservation.getRequestHash(),
                reservation.getCreatedAt()) == 1;
    }

    @Override
    public Optional<Integer> findOperationStatus(UUID id) {
        return repository.findOperationStatus(id);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOperation(IdempotencyRecord receipt, int responseStatus) {
        repository.saveAndFlush(receipt);
        if (repository.updateOperationStatus(receipt.getId(), responseStatus) != 1) {
            throw new IllegalStateException("Reservation disappeared while completing operation");
        }
    }

    @Override
    public IdempotencyRecord save(IdempotencyRecord record) {
        return repository.save(record);
    }
    @Override
    public IdempotencyRecord saveAndFlush(IdempotencyRecord record) {
        return repository.saveAndFlush(record);
    }
    @Override
    public void delete(IdempotencyRecord record) {
        repository.delete(record);
    }
}
