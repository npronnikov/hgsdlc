package ru.hgd.sdlc.application.team.port.out;

import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.domain.team.Team;

public interface TeamRepository extends TeamIdentityQueries {
    Team save(Team team);
}
