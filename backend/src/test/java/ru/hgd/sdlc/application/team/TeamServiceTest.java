package ru.hgd.sdlc.application.team;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.team.command.CreateTeamCommand;
import ru.hgd.sdlc.application.team.command.UpdateTeamCommand;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

class TeamServiceTest {

    @Test
    void createMarksNewTeamAsNonDefault() {
        TeamRepository repository = Mockito.mock(TeamRepository.class);
        Mockito.when(repository.save(Mockito.any(Team.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        TeamService service = new TeamService(repository);
        Team created = service.create(new CreateTeamCommand("Delivery Team"));

        Assertions.assertEquals("Delivery Team", created.getName());
        Assertions.assertFalse(created.isDefaultTeam());
        Assertions.assertEquals(TeamStatus.ACTIVE, created.getStatus());
    }

    @Test
    void updateRejectsArchivingDefaultTeam() {
        UUID teamId = UUID.randomUUID();
        TeamRepository repository = Mockito.mock(TeamRepository.class);
        Mockito.when(repository.findById(teamId)).thenReturn(Optional.of(existingTeam(teamId, true, 3L)));

        TeamService service = new TeamService(repository);

        Assertions.assertThrows(
                ValidationException.class,
                () -> service.update(new UpdateTeamCommand(
                        teamId,
                        null,
                        TeamStatus.ARCHIVED,
                        3L
                ))
        );
    }

    private Team existingTeam(UUID id, boolean defaultTeam, long resourceVersion) {
        Instant now = Instant.now();
        Team team = new Team();
        team.setId(id);
        team.setName("Default Team");
        team.setDefaultTeam(defaultTeam);
        team.setStatus(TeamStatus.ACTIVE);
        team.setCreatedAt(now);
        team.setUpdatedAt(now);
        team.setResourceVersion(resourceVersion);
        return team;
    }
}
