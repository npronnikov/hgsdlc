package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl.RegistryLock;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.port.out.CatalogMirrorCleanupStore;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static ru.hgd.sdlc.domain.publication.PublicationJob.CATALOG_PR_TARGET_PREFIX;
import static ru.hgd.sdlc.domain.publication.PublicationJob.PR_CLOSED_ERROR;
import static ru.hgd.sdlc.domain.publication.PublicationJob.PR_CLOSED_STEP;

@Repository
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
        return hasUnresolvedPublication(binding, args, false);
    }

    @Override
    public boolean hasUnresolvedCatalogPublication() {
        return hasUnresolvedPublication("", Map.of(), true);
    }

    @Override
    public boolean hasUnresolvedCatalogPublicationForRequest(UUID requestId) {
        return hasUnresolvedPublication("AND r.id = :requestId", Map.of("requestId", requestId), true);
    }

    @Override
    public boolean hasUnresolvedCatalogPublicationForProvider(UUID providerId) {
        String target = CATALOG_PR_TARGET_PREFIX + providerId + ":%";
        return hasUnresolvedPublication("""
                AND (j.log_excerpt LIKE :providerFirstLine OR j.log_excerpt LIKE :providerLaterLine)
                """, Map.of("providerFirstLine", target, "providerLaterLine", "%\n" + target), true);
    }

    private boolean hasUnresolvedPublication(String binding, Map<String, ?> bindingArgs, boolean latestAttemptOnly) {
        String latest = latestAttemptOnly ? """
                AND NOT EXISTS (
                    SELECT 1 FROM publication_jobs newer WHERE newer.request_id = j.request_id
                        AND (newer.attempt_no > j.attempt_no
                            OR (newer.attempt_no = j.attempt_no AND newer.created_at > j.created_at))
                )
                """ : "";
        // A failed push can still need its mirror for reconciliation. Settings can move until a PR intent is durable.
        String failedPush = latestAttemptOnly ? "" : "OR (j.status = 'FAILED' AND j.step = 'push_branch')";
        var args = new HashMap<String, Object>(bindingArgs);
        args.put("closedStep", PR_CLOSED_STEP);
        args.put("closedError", PR_CLOSED_ERROR);
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM publication_jobs j LEFT JOIN publication_requests r ON r.id = j.request_id
                    WHERE COALESCE(r.status, '') <> 'PUBLISHED'
                        AND COALESCE(j.step, '') <> :closedStep
                        AND (
                            (j.status = 'RUNNING' AND (j.branch_name IS NOT NULL
                                OR j.step IN ('catalog_prepare', 'git_prepare', 'git_commit', 'push_branch', 'create_pr')))
                            OR (j.status = 'FAILED' AND j.step = 'create_pr')
                            OR (NULLIF(TRIM(j.pr_url), '') IS NOT NULL
                                AND NOT (j.status = 'COMPLETED' AND COALESCE(r.status, '') = 'FAILED'
                                    AND COALESCE(r.last_error, '') = :closedError))
                            OR (j.status = 'FAILED' AND j.step = 'failed' AND j.branch_name IS NOT NULL
                                AND COALESCE(j.log_excerpt, '') NOT LIKE 'catalog-destination-v1:%%')
                            %s
                        )
                        %s
                        %s
                )
                """.formatted(failedPush, binding, latest), args, Boolean.class));
    }

    private Optional<Owner> owner(String sql) {
        return jdbc.query(sql, (row, index) -> new Owner(
                new Identity(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class)),
                row.getString("workspace_root"), State.valueOf(row.getString("state")))).stream().findFirst();
    }
}
