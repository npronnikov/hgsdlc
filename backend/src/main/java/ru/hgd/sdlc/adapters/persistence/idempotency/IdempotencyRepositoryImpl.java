package ru.hgd.sdlc.adapters.persistence.idempotency;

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
