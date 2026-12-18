package ru.hgd.sdlc.adapters.persistence.catalog.skill;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TagJpaRepository extends JpaRepository<TagPersistenceEntity, String> {
    List<TagPersistenceEntity> findByCodeIn(List<String> codes);
}
