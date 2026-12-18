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
    public SkillRepositoryImpl(
            SkillJpaRepository skillRepository,
            SkillFileJpaRepository skillFileRepository,
            TagJpaRepository tagRepository
    ) {
        this.skillRepository = skillRepository;
        this.skillFileRepository = skillFileRepository;
        this.tagRepository = tagRepository;
    }
    @Override
    public Optional<SkillVersion> findFirstBySkillIdAndStatusOrderBySavedAtDesc(String skillId, SkillStatus status) {
        return skillRepository.findFirstBySkillIdAndStatusOrderBySavedAtDesc(skillId, status).map(SkillVersionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<SkillVersion> findFirstBySkillIdAndVersionOrderBySavedAtDesc(String skillId, String version) {
        return skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version).map(SkillVersionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<SkillVersion> findFirstByCanonicalNameAndStatus(String canonicalName, SkillStatus status) {
        return skillRepository.findFirstByCanonicalNameAndStatus(canonicalName, status).map(SkillVersionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<SkillVersion> findFirstByCanonicalName(String canonicalName) {
        return skillRepository.findFirstByCanonicalName(canonicalName).map(SkillVersionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<SkillVersion> findById(UUID id) {
        return skillRepository.findById(id).map(SkillVersionPersistenceEntity::toDomain);
    }
    @Override
    public List<SkillVersion> findBySkillIdOrderBySavedAtDesc(String skillId) {
        return skillRepository.findBySkillIdOrderBySavedAtDesc(skillId).stream().map(SkillVersionPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<SkillVersion> findByPublicationStatusOrderBySavedAtDesc(PublicationStatus publicationStatus) {
        return skillRepository.findByPublicationStatusOrderBySavedAtDesc(publicationStatus).stream().map(SkillVersionPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<SkillVersion> findAllByOrderBySavedAtDesc() {
        return skillRepository.findAllByOrderBySavedAtDesc().stream().map(SkillVersionPersistenceEntity::toDomain).toList();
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
        ).stream().map(SkillVersionPersistenceEntity::toDomain).toList();
    }
    @Override
    public SkillVersion save(SkillVersion skillVersion) {
        return skillRepository.saveAndFlush(SkillVersionPersistenceEntity.fromDomain(skillVersion)).toDomain();
    }
    @Override
    public SkillVersion saveAndFlush(SkillVersion skillVersion) {
        return skillRepository.saveAndFlush(SkillVersionPersistenceEntity.fromDomain(skillVersion)).toDomain();
    }
    @Override
    public void delete(SkillVersion skillVersion) {
        skillRepository.delete(SkillVersionPersistenceEntity.fromDomain(skillVersion));
    }
    @Override
    public List<SkillFileEntity> findBySkillVersionIdOrderByPathAsc(UUID skillVersionId) {
        return skillFileRepository.findBySkillVersionIdOrderByPathAsc(skillVersionId).stream().map(SkillFilePersistenceEntity::toDomain).toList();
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
        return skillFileRepository.saveAll(files.stream().map(SkillFilePersistenceEntity::fromDomain).toList()).stream().map(SkillFilePersistenceEntity::toDomain).toList();
    }
    @Override
    public List<TagEntity> findAll() {
        return tagRepository.findAll().stream().map(TagPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<TagEntity> findByCodeIn(List<String> codes) {
        return tagRepository.findByCodeIn(codes).stream().map(TagPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<TagEntity> saveAllTags(List<TagEntity> tags) {
        return tagRepository.saveAll(tags.stream().map(TagPersistenceEntity::fromDomain).toList()).stream().map(TagPersistenceEntity::toDomain).toList();
    }
}
