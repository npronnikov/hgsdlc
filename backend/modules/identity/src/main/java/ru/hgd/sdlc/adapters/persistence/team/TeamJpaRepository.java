package ru.hgd.sdlc.adapters.persistence.team;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TeamJpaRepository extends JpaRepository<TeamPersistenceEntity, UUID> {
    Optional<TeamPersistenceEntity> findByDefaultTeamTrue();

    List<TeamPersistenceEntity> findAllByOrderByNameAsc();
}
