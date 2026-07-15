package ru.hgd.sdlc.adapters.persistence.settings;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScmProviderConfigJpaRepository extends JpaRepository<ScmProviderConfig, UUID> {
    List<ScmProviderConfig> findAllByOrderByNameAsc();

    Optional<ScmProviderConfig> findByNameIgnoreCase(String name);
}
