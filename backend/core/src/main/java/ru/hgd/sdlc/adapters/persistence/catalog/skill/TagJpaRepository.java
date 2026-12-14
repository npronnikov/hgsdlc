package ru.hgd.sdlc.adapters.persistence.catalog.skill;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;

import java.util.List;

public interface TagJpaRepository extends JpaRepository<TagEntity, String> {
    List<TagEntity> findByCodeIn(List<String> codes);
}
