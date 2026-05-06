package ru.hgd.sdlc.adapters.persistence.catalog.skill;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;

import java.util.List;
import java.util.UUID;

public interface SkillFileJpaRepository extends JpaRepository<SkillFileEntity, UUID> {
    List<SkillFileEntity> findBySkillVersionIdOrderByPathAsc(UUID skillVersionId);

    void deleteBySkillVersionId(UUID skillVersionId);
}
