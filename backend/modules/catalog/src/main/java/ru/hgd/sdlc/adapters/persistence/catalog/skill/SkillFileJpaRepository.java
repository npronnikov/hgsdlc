package ru.hgd.sdlc.adapters.persistence.catalog.skill;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SkillFileJpaRepository extends JpaRepository<SkillFilePersistenceEntity, UUID> {
    List<SkillFilePersistenceEntity> findBySkillVersionIdOrderByPathAsc(UUID skillVersionId);

    void deleteBySkillVersionId(UUID skillVersionId);
}
