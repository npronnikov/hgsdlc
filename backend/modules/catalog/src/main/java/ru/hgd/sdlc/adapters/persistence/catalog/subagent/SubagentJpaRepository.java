package ru.hgd.sdlc.adapters.persistence.catalog.subagent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SubagentJpaRepository extends JpaRepository<SubagentVersionPersistenceEntity, UUID> {
    Optional<SubagentVersionPersistenceEntity> findFirstBySubagentIdAndStatusOrderBySavedAtDesc(String subagentId, SubagentStatus status);

    Optional<SubagentVersionPersistenceEntity> findFirstBySubagentIdAndVersionOrderBySavedAtDesc(String subagentId, String version);

    Optional<SubagentVersionPersistenceEntity> findFirstByCanonicalNameAndStatus(String canonicalName, SubagentStatus status);

    Optional<SubagentVersionPersistenceEntity> findFirstByCanonicalName(String canonicalName);

    List<SubagentVersionPersistenceEntity> findBySubagentIdOrderBySavedAtDesc(String subagentId);

    List<SubagentVersionPersistenceEntity> findByPublicationStatusOrderBySavedAtDesc(PublicationStatus publicationStatus);

    List<SubagentVersionPersistenceEntity> findAllByOrderBySavedAtDesc();

    @Query(value = """
            WITH ranked AS (
                SELECT s.*,
                       ROW_NUMBER() OVER (
                           PARTITION BY s.subagent_id
                           ORDER BY CASE WHEN s.status = 'PUBLISHED' THEN 0 ELSE 1 END, s.saved_at DESC, s.id DESC
                       ) AS rn
                FROM subagents s
            ),
            latest AS (
                SELECT *
                FROM ranked
                WHERE rn = 1
            )
            SELECT l.*
            FROM latest l
            WHERE (:search IS NULL OR LOWER(COALESCE(l.name, '') || ' ' || COALESCE(l.subagent_id, '') || ' '
                || COALESCE(l.canonical_name, '') || ' ' || COALESCE(l.description, '') || ' '
                || COALESCE(l.coding_agent, '') || ' ' || COALESCE(l.platform_code, '')) LIKE CONCAT('%', LOWER(:search), '%'))
              AND (:codingAgent IS NULL OR l.coding_agent = :codingAgent)
              AND (:status IS NULL OR l.status = :status)
              AND (:teamCode IS NULL OR l.team_code = :teamCode)
              AND (:scope IS NULL OR l.scope = :scope)
              AND (:platformCode IS NULL OR l.platform_code = :platformCode)
              AND (:lifecycleStatus IS NULL OR l.lifecycle_status = :lifecycleStatus)
              AND (:version IS NULL OR l.version = :version)
              AND (:tag IS NULL OR LOWER(COALESCE(l.tags_json, '')) LIKE CONCAT('%', LOWER(:tag), '%'))
              AND (
                  :hasDescription IS NULL
                  OR (:hasDescription = TRUE AND l.description IS NOT NULL AND BTRIM(l.description) <> '')
                  OR (:hasDescription = FALSE AND (l.description IS NULL OR BTRIM(l.description) = ''))
              )
              AND (
                  CAST(:cursorSavedAt AS timestamp) IS NULL OR CAST(:cursorId AS uuid) IS NULL
                  OR (l.saved_at, l.id) < (:cursorSavedAt, :cursorId)
              )
            ORDER BY l.saved_at DESC, l.id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<SubagentVersionPersistenceEntity> queryLatestForCatalog(
            @Param("search") String search,
            @Param("codingAgent") String codingAgent,
            @Param("status") String status,
            @Param("teamCode") String teamCode,
            @Param("scope") String scope,
            @Param("platformCode") String platformCode,
            @Param("lifecycleStatus") String lifecycleStatus,
            @Param("version") String version,
            @Param("tag") String tag,
            @Param("hasDescription") Boolean hasDescription,
            @Param("cursorSavedAt") Instant cursorSavedAt,
            @Param("cursorId") UUID cursorId,
            @Param("limit") int limit
    );
}
