package ru.hgd.sdlc.adapters.persistence.idempotency;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class IdempotencyRepositoryImpl implements IdempotencyRepository {
    private final IdempotencyJpaRepository repository;
    private final RuntimePersistenceDialect dialect;
    private final JdbcTemplate jdbc;

    public IdempotencyRepositoryImpl(IdempotencyJpaRepository repository, JdbcTemplate jdbc) {
        this.repository = repository;
        this.jdbc = jdbc;
        dialect = RuntimePersistenceDialect.from(jdbc);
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
        if (dialect == RuntimePersistenceDialect.H2) {
            return repository.insertReservationH2(reservation.getId(), reservation.getIdempotencyKey(),
                    reservation.getScope(), reservation.getRequestHash(), reservation.getCreatedAt(),
                    reservation.getActorUserId()) == 1;
        }
        return repository.insertReservation(
                reservation.getId(),
                reservation.getIdempotencyKey(),
                reservation.getScope(),
                reservation.getRequestHash(),
                reservation.getCreatedAt(),
                reservation.getActorUserId()) == 1;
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
    @Transactional(readOnly = true)
    public Instant databaseNow() {
        return jdbc.queryForObject("SELECT CURRENT_TIMESTAMP", OffsetDateTime.class).toInstant();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int deleteCompletedBefore(Instant cutoff, int limit) {
        return repository.deleteCompletedBefore(cutoff, limit);
    }

    @Override
    public IdempotencyRecord saveAndFlush(IdempotencyRecord record) {
        return repository.saveAndFlush(record);
    }
}
