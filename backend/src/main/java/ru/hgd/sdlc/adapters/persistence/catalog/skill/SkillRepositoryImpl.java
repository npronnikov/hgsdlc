package ru.hgd.sdlc.adapters.persistence.catalog.skill;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class SkillRepositoryImpl implements SkillRepository {
    private final SkillJpaRepository skillRepository;
    private final SkillFileJpaRepository skillFileRepository;
    private final TagJpaRepository tagRepository;
    private final ru.hgd.sdlc.adapters.persistence.catalog.TagProvisioningAdapter tagProvisioning;
    private final ru.hgd.sdlc.application.shared.conflict.ConcurrentInsertConflictClassifier conflictClassifier;
    public SkillRepositoryImpl(
            SkillJpaRepository skillRepository,
            SkillFileJpaRepository skillFileRepository,
            TagJpaRepository tagRepository,
            ru.hgd.sdlc.adapters.persistence.catalog.TagProvisioningAdapter tagProvisioning,
            ru.hgd.sdlc.application.shared.conflict.ConcurrentInsertConflictClassifier conflictClassifier
    ) {
        this.skillRepository = skillRepository;
        this.skillFileRepository = skillFileRepository;
        this.tagRepository = tagRepository;
        this.tagProvisioning = tagProvisioning;
        this.conflictClassifier = conflictClassifier;
    }
    @Override
    public Optional<SkillVersion> findFirstBySkillIdAndStatusOrderBySavedAtDesc(String skillId, SkillStatus status) {
        return skillRepository.findFirstBySkillIdAndStatusOrderBySavedAtDesc(skillId, status);
    }
    @Override
    public Optional<SkillVersion> findFirstBySkillIdAndVersionOrderBySavedAtDesc(String skillId, String version) {
        return skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version);
    }
    @Override
    public Optional<SkillVersion> findFirstByCanonicalNameAndStatus(String canonicalName, SkillStatus status) {
        return skillRepository.findFirstByCanonicalNameAndStatus(canonicalName, status);
    }
    @Override
    public Optional<SkillVersion> findFirstByCanonicalName(String canonicalName) {
        return skillRepository.findFirstByCanonicalName(canonicalName);
    }
    @Override
    public Optional<SkillVersion> findById(UUID id) {
        return skillRepository.findById(id);
    }
    @Override
    public List<SkillVersion> findBySkillIdOrderBySavedAtDesc(String skillId) {
        return skillRepository.findBySkillIdOrderBySavedAtDesc(skillId);
    }
    @Override
    public List<SkillVersion> findByPublicationStatusOrderBySavedAtDesc(PublicationStatus publicationStatus) {
        return skillRepository.findByPublicationStatusOrderBySavedAtDesc(publicationStatus);
    }
    @Override
    public List<SkillVersion> findAllByOrderBySavedAtDesc() {
        return skillRepository.findAllByOrderBySavedAtDesc();
    }
    @Override
    public List<SkillVersion> queryLatestForCatalog(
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
    ) {
        return skillRepository.queryLatestForCatalog(
                search,
                codingAgent,
                status,
                teamCode,
                scope,
                platformCode,
                skillKind,
                lifecycleStatus,
                version,
                tag,
                hasDescription,
                cursorSavedAt,
                cursorId,
                limit
        );
    }
    @Override
    public SkillVersion save(SkillVersion skillVersion) {
        try {
            return skillRepository.saveAndFlush(skillVersion);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            // P01: конкурентный first-create того же canonical_name — известный
            // conflict 409; неизвестные integrity-сбои не маскируются.
            ru.hgd.sdlc.domain.shared.ConflictException conflict =
                    conflictClassifier.asConflictIfConcurrentlyCreated(
                            () -> skillRepository.findFirstByCanonicalName(skillVersion.getCanonicalName())
                                    .filter(found -> !found.getId().equals(skillVersion.getId())),
                            "Skill version already exists (created concurrently): " + skillVersion.getCanonicalName());
            if (conflict != null) {
                throw conflict;
            }
            throw ex;
        }
    }
    @Override
    public SkillVersion saveAndFlush(SkillVersion skillVersion) {
        return skillRepository.saveAndFlush(skillVersion);
    }
    @Override
    public void delete(SkillVersion skillVersion) {
        skillRepository.delete(skillVersion);
    }
    @Override
    public List<SkillFileEntity> findBySkillVersionIdOrderByPathAsc(UUID skillVersionId) {
        return skillFileRepository.findBySkillVersionIdOrderByPathAsc(skillVersionId);
    }
    @Override
    public void deleteBySkillVersionId(UUID skillVersionId) {
        skillFileRepository.deleteBySkillVersionId(skillVersionId);
    }
    @Override
    public void flush() {
        skillFileRepository.flush();
    }
    @Override
    public List<SkillFileEntity> saveAll(List<SkillFileEntity> files) {
        return skillFileRepository.saveAll(files);
    }
    @Override
    public List<TagEntity> findAll() {
        return tagRepository.findAll();
    }
    @Override
    public List<TagEntity> findByCodeIn(List<String> codes) {
        return tagRepository.findByCodeIn(codes);
    }
    @Override
    public List<TagEntity> saveAllTags(List<TagEntity> tags) {
        // P01: get-or-create с обработкой гонки в отдельной транзакции
        tagProvisioning.createTags(tags);
        return tags;
    }
}
