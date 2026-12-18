package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static ru.hgd.sdlc.domain.publication.PublicationJob.CATALOG_PR_TARGET_PREFIX;
import static ru.hgd.sdlc.domain.publication.PublicationJob.PR_CLOSED_ERROR;
import static ru.hgd.sdlc.domain.publication.PublicationJob.PR_CLOSED_STEP;

public class CatalogPublicationStateStoreImpl implements CatalogPublicationStateStore {
    private final NamedParameterJdbcTemplate jdbc;

    public CatalogPublicationStateStoreImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean hasUnresolvedCatalogPublication() {
        return hasUnresolvedPublication("", Map.of());
    }

    @Override
    public boolean hasUnresolvedCatalogPublicationForRequest(UUID requestId) {
        return hasUnresolvedPublication("AND r.id = :requestId", Map.of("requestId", requestId));
    }

    @Override
    public boolean hasUnresolvedCatalogPublicationForProvider(UUID providerId) {
        String target = CATALOG_PR_TARGET_PREFIX + providerId + ":%";
        return hasUnresolvedPublication("""
                AND (j.log_excerpt LIKE :providerFirstLine OR j.log_excerpt LIKE :providerLaterLine)
                """, Map.of("providerFirstLine", target, "providerLaterLine", "%\n" + target));
    }

    private boolean hasUnresolvedPublication(String binding, Map<String, ?> bindingArgs) {
        String latest = """
                AND NOT EXISTS (
                    SELECT 1 FROM publication_jobs newer WHERE newer.request_id = j.request_id
                        AND (newer.attempt_no > j.attempt_no
                            OR (newer.attempt_no = j.attempt_no AND newer.created_at > j.created_at))
                )
                """;
        var args = new HashMap<String, Object>(bindingArgs);
        args.put("closedStep", PR_CLOSED_STEP);
        args.put("closedError", PR_CLOSED_ERROR);
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM publication_jobs j LEFT JOIN publication_requests r ON r.id = j.request_id
                    WHERE COALESCE(r.status, '') <> 'PUBLISHED'
                        AND COALESCE(j.step, '') NOT IN (:closedStep, 'pr_commit_mismatch')
                        AND (
                            (j.status = 'RUNNING' AND (j.branch_name IS NOT NULL
                                OR j.step IN ('catalog_prepare', 'git_prepare', 'git_commit', 'push_branch', 'create_pr')))
                            OR (j.status = 'FAILED' AND j.step IN ('create_pr', 'push_branch'))
                            OR (NULLIF(TRIM(j.pr_url), '') IS NOT NULL
                                AND NOT (j.status = 'COMPLETED' AND COALESCE(r.status, '') = 'FAILED'
                                    AND COALESCE(r.last_error, '') = :closedError))
                            OR (j.status = 'FAILED' AND j.step = 'failed' AND j.branch_name IS NOT NULL
                                AND COALESCE(j.log_excerpt, '') NOT LIKE 'catalog-destination-v1:%%')
                        )
                        %s
                        %s
                )
                """.formatted(binding, latest), args, Boolean.class));
    }

}
