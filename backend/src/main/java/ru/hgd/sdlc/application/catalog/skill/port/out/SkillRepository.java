package ru.hgd.sdlc.application.catalog.skill.port.out;

import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SkillRepository {
    Optional<SkillVersion> findFirstBySkillIdAndStatusOrderBySavedAtDesc(String skillId, SkillStatus status);

    Optional<SkillVersion> findFirstBySkillIdAndVersionOrderBySavedAtDesc(String skillId, String version);

    Optional<SkillVersion> findFirstByCanonicalNameAndStatus(String canonicalName, SkillStatus status);

    Optional<SkillVersion> findFirstByCanonicalName(String canonicalName);

    Optional<SkillVersion> findById(UUID id);

    List<SkillVersion> findBySkillIdOrderBySavedAtDesc(String skillId);

    List<SkillVersion> findByPublicationStatusOrderBySavedAtDesc(PublicationStatus publicationStatus);

    List<SkillVersion> findAllByOrderBySavedAtDesc();

    List<SkillVersion> queryLatestForCatalog(
            String search,
            String codingAgent,
            String status,
            String teamCode,
            String scope,
            String platformCode,
            String skillKind,
            String lifecycleStatus,
            String version,
            String tag,
            Boolean hasDescription,
            Instant cursorSavedAt,
            UUID cursorId,
            int limit
    );

    SkillVersion save(SkillVersion skillVersion);

    SkillVersion saveAndFlush(SkillVersion skillVersion);

    void delete(SkillVersion skillVersion);

    List<SkillFileEntity> findBySkillVersionIdOrderByPathAsc(UUID skillVersionId);

    void deleteBySkillVersionId(UUID skillVersionId);

    void flush();

    List<SkillFileEntity> saveAll(List<SkillFileEntity> files);

    List<TagEntity> findAll();

    List<TagEntity> findByCodeIn(List<String> codes);

    List<TagEntity> saveAllTags(List<TagEntity> tags);
}
