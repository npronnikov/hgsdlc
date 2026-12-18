package ru.hgd.sdlc.adapters.persistence.catalog.subagent;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.TagJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.TagPersistenceEntity;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class SubagentRepositoryImpl implements SubagentRepository {
    private final SubagentJpaRepository subagentRepository;
    private final TagJpaRepository tagRepository;

    public SubagentRepositoryImpl(SubagentJpaRepository subagentRepository, TagJpaRepository tagRepository) {
        this.subagentRepository = subagentRepository;
        this.tagRepository = tagRepository;
    }

    @Override
    public Optional<SubagentVersion> findFirstBySubagentIdAndStatusOrderBySavedAtDesc(String subagentId, SubagentStatus status) {
        return subagentRepository.findFirstBySubagentIdAndStatusOrderBySavedAtDesc(subagentId, status).map(SubagentVersionPersistenceEntity::toDomain);
    }

    @Override
    public Optional<SubagentVersion> findFirstBySubagentIdAndVersionOrderBySavedAtDesc(String subagentId, String version) {
        return subagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagentId, version).map(SubagentVersionPersistenceEntity::toDomain);
    }

    @Override
    public Optional<SubagentVersion> findFirstByCanonicalNameAndStatus(String canonicalName, SubagentStatus status) {
        return subagentRepository.findFirstByCanonicalNameAndStatus(canonicalName, status).map(SubagentVersionPersistenceEntity::toDomain);
    }

    @Override
    public Optional<SubagentVersion> findFirstByCanonicalName(String canonicalName) {
        return subagentRepository.findFirstByCanonicalName(canonicalName).map(SubagentVersionPersistenceEntity::toDomain);
    }

    @Override
    public Optional<SubagentVersion> findById(UUID id) {
        return subagentRepository.findById(id).map(SubagentVersionPersistenceEntity::toDomain);
    }

    @Override
    public List<SubagentVersion> findBySubagentIdOrderBySavedAtDesc(String subagentId) {
        return subagentRepository.findBySubagentIdOrderBySavedAtDesc(subagentId).stream().map(SubagentVersionPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<SubagentVersion> findByPublicationStatusOrderBySavedAtDesc(PublicationStatus publicationStatus) {
        return subagentRepository.findByPublicationStatusOrderBySavedAtDesc(publicationStatus).stream().map(SubagentVersionPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<SubagentVersion> findAllByOrderBySavedAtDesc() {
        return subagentRepository.findAllByOrderBySavedAtDesc().stream().map(SubagentVersionPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<SubagentVersion> queryLatestForCatalog(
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
    ) {
        return subagentRepository.queryLatestForCatalog(
                search,
                codingAgent,
                status,
                teamCode,
                scope,
                platformCode,
                lifecycleStatus,
                version,
                tag,
                hasDescription,
                cursorSavedAt,
                cursorId,
                limit
        ).stream().map(SubagentVersionPersistenceEntity::toDomain).toList();
    }

    @Override
    public SubagentVersion save(SubagentVersion subagentVersion) {
        return subagentRepository.saveAndFlush(SubagentVersionPersistenceEntity.fromDomain(subagentVersion)).toDomain();
    }

    @Override
    public SubagentVersion saveAndFlush(SubagentVersion subagentVersion) {
        return subagentRepository.saveAndFlush(SubagentVersionPersistenceEntity.fromDomain(subagentVersion)).toDomain();
    }

    @Override
    public void delete(SubagentVersion subagentVersion) {
        subagentRepository.delete(SubagentVersionPersistenceEntity.fromDomain(subagentVersion));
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
