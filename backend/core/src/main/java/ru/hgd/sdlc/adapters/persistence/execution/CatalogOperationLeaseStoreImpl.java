package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

public class CatalogOperationLeaseStoreImpl implements CatalogOperationLeaseStore {
    private final JdbcTemplate jdbc;
    private final RuntimePersistenceDialect dialect;
    private final String now;
    private final String deadline;

    public CatalogOperationLeaseStoreImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        dialect = RuntimePersistenceDialect.from(jdbc);
        now = "clock_timestamp()";
        deadline = dialect == RuntimePersistenceDialect.POSTGRESQL
                ? now + " + (? * INTERVAL '1 millisecond')"
                : "DATEADD('MILLISECOND', ?, clock_timestamp())";
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<UUID> tryAcquire(Kind kind, Duration ttl) {
        UUID token = UUID.randomUUID();
        int updated = jdbc.update("""
                UPDATE catalog_operation_lease SET operation_token=?, operation_kind=?, lease_until=%s
                WHERE catalog_key='catalog' AND (operation_token IS NULL OR lease_until <= %s)
                """.formatted(deadline, now), token, kind.name(), ttl.toMillis());
        return updated == 1 ? Optional.of(token) : Optional.empty();
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean renew(UUID token, Duration ttl) {
        return jdbc.update("""
                UPDATE catalog_operation_lease SET lease_until=%s
                WHERE catalog_key='catalog' AND operation_token=? AND lease_until > %s
                """.formatted(deadline, now), ttl.toMillis(), token) == 1;
    }

    @Override
    public boolean isCurrent(UUID token) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT operation_token = ? AND lease_until > %s FROM catalog_operation_lease
                WHERE catalog_key='catalog'
                """.formatted(now), Boolean.class, token));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockCurrent(UUID token) {
        lockRow("FOR UPDATE");
        if (!isCurrent(token)) {
            throw new ConflictException("Catalog operation lease was lost");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForMutation() {
        lockRow("FOR UPDATE");
        boolean repairing = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT operation_kind = 'FULL_REPAIR' AND lease_until > %s
                FROM catalog_operation_lease WHERE catalog_key='catalog'
                """.formatted(now), Boolean.class));
        if (repairing) {
            throw new ConflictException("Full catalog repair is in progress");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForSnapshot() {
        lockRow(dialect.shareLock());
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(UUID token) {
        jdbc.update("""
                UPDATE catalog_operation_lease SET operation_token=NULL, operation_kind=NULL, lease_until=NULL
                WHERE catalog_key='catalog' AND operation_token=?
                """, token);
    }

    private void lockRow(String clause) {
        jdbc.queryForObject("SELECT catalog_key FROM catalog_operation_lease WHERE catalog_key='catalog' " + clause,
                String.class);
    }
}
