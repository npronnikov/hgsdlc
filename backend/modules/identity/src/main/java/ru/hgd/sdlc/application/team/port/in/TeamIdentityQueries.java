package ru.hgd.sdlc.application.team.port.in;

import ru.hgd.sdlc.domain.team.Team;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read-only team identity access for project, authorization and read-model composition. */
public interface TeamIdentityQueries {
    Optional<Team> findById(UUID id);
    Optional<Team> findDefaultTeam();
    List<Team> findAllById(Collection<UUID> ids);
    List<Team> findAllByOrderByNameAsc();
}
