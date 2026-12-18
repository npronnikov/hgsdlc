package ru.hgd.sdlc.adapters.persistence.settings;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScmProviderConfigJpaRepository extends JpaRepository<ScmProviderPersistenceEntity, UUID> {
    List<ScmProviderPersistenceEntity> findAllByOrderByNameAsc();

    Optional<ScmProviderPersistenceEntity> findByNameIgnoreCase(String name);
}
