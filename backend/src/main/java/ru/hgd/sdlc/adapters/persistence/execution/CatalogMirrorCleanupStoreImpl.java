package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl.RegistryLock;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.port.out.CatalogMirrorCleanupStore;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@Conditional(WorkerExecutionMode.V2Schema.class)
class CatalogMirrorCleanupStoreImpl implements CatalogMirrorCleanupStore {
    private static final String OWNER = """
            SELECT worker_id, incarnation_id, workspace_root, state FROM run_workers WHERE catalog_owner
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final RuntimePersistenceDialect dialect;

    CatalogMirrorCleanupStoreImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
        dialect = RuntimePersistenceDialect.from(jdbc.getJdbcTemplate());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Owner> lockOwner() {
        WorkerRegistryRepositoryImpl.lockRegistry(jdbc, dialect, RegistryLock.CATALOG_OWNER);
        return owner(OWNER + dialect.shareLock());
    }

    @Override
    public Optional<Owner> findOwner() {
        return owner(OWNER);
    }

    @Override
    public boolean hasUnresolvedPublication(String repoKey) {
        String binding = repoKey == null ? "" : """
                AND (COALESCE(split_part(j.log_excerpt, chr(10), 2), '') NOT LIKE 'mirror-key:%'
                    OR split_part(j.log_excerpt, chr(10), 2) = :binding)
                """;
        var args = repoKey == null ? Map.<String, String>of()
                : Map.of("binding", CatalogMirrorAccess.publicationMirrorBinding(repoKey));
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM publication_jobs j LEFT JOIN publication_requests r ON r.id = j.request_id
                    WHERE (r.id IS NULL OR r.status IN ('PUBLISHING', 'FAILED', 'APPROVED'))
                        AND (
                            (j.status IN ('RUNNING', 'FAILED') AND j.step IN ('push_branch', 'create_pr'))
                            OR (j.status = 'RUNNING' AND j.branch_name IS NOT NULL)
                            OR (j.status = 'COMPLETED' AND r.status = 'PUBLISHING' AND j.pr_url IS NOT NULL)
                            OR (j.status = 'FAILED' AND j.step = 'failed' AND j.branch_name IS NOT NULL
                                AND COALESCE(j.log_excerpt, '') NOT LIKE 'catalog-destination-v1:%%')
                        )
                        %s
                )
                """.formatted(binding), args, Boolean.class));
    }

    private Optional<Owner> owner(String sql) {
        return jdbc.query(sql, (row, index) -> new Owner(
                new Identity(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class)),
                row.getString("workspace_root"), State.valueOf(row.getString("state")))).stream().findFirst();
    }
}
