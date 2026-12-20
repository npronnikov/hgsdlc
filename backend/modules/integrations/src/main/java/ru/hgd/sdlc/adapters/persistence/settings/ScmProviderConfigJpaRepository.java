package ru.hgd.sdlc.adapters.persistence.settings;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScmProviderConfigJpaRepository extends JpaRepository<ScmProviderPersistenceEntity, UUID> {
    List<ScmProviderPersistenceEntity> findAllByOrderByNameAsc();

    Optional<ScmProviderPersistenceEntity> findByNameIgnoreCase(String name);

    @Query("""
            select new ru.hgd.sdlc.domain.settings.ScmProviderConfig(
                p.id, p.name, p.scmProvider, p.apiBaseUrl, p.username, p.secretRef,
                p.createdAt, p.updatedAt, p.resourceVersion)
            from ScmProviderConfig p where p.id = :id
            """)
    Optional<ScmProviderConfig> findCurrentById(@Param("id") UUID id);
}
