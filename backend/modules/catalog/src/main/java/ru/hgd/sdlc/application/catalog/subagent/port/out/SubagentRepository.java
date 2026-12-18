package ru.hgd.sdlc.application.catalog.subagent.port.out;

import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentVersionQueries;

import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SubagentRepository extends SubagentVersionQueries {
    Optional<SubagentVersion> findFirstBySubagentIdAndStatusOrderBySavedAtDesc(String subagentId, SubagentStatus status);

    Optional<SubagentVersion> findFirstBySubagentIdAndVersionOrderBySavedAtDesc(String subagentId, String version);

    Optional<SubagentVersion> findFirstByCanonicalNameAndStatus(String canonicalName, SubagentStatus status);

    Optional<SubagentVersion> findById(UUID id);

    List<SubagentVersion> findBySubagentIdOrderBySavedAtDesc(String subagentId);

    List<SubagentVersion> findByPublicationStatusOrderBySavedAtDesc(PublicationStatus publicationStatus);

    List<SubagentVersion> findAllByOrderBySavedAtDesc();

    List<SubagentVersion> queryLatestForCatalog(
            String search,
            String codingAgent,
            String status,
            String teamCode,
            String scope,
            String platformCode,
            String lifecycleStatus,
            String version,
            String tag,
            Boolean hasDescription,
            Instant cursorSavedAt,
            UUID cursorId,
            int limit
    );

    SubagentVersion save(SubagentVersion subagentVersion);

    SubagentVersion saveAndFlush(SubagentVersion subagentVersion);

    void delete(SubagentVersion subagentVersion);

    List<TagEntity> findAll();

    List<TagEntity> findByCodeIn(List<String> codes);

    List<TagEntity> saveAllTags(List<TagEntity> tags);
}
