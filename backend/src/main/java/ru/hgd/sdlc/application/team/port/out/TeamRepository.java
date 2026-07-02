package ru.hgd.sdlc.application.team.port.out;

import ru.hgd.sdlc.domain.team.Team;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TeamRepository {
    Optional<Team> findById(UUID id);

    Optional<Team> findDefaultTeam();

    List<Team> findAllById(Collection<UUID> ids);

    List<Team> findAllByOrderByNameAsc();

    Team save(Team team);
}
