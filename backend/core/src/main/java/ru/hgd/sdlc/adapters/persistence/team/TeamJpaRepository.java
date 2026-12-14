package ru.hgd.sdlc.adapters.persistence.team;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.team.Team;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TeamJpaRepository extends JpaRepository<Team, UUID> {
    Optional<Team> findByDefaultTeamTrue();

    List<Team> findAllByOrderByNameAsc();
}
