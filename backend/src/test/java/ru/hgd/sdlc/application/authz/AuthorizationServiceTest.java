package ru.hgd.sdlc.application.authz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.team.Team;

@ExtendWith(MockitoExtension.class)
class AuthorizationServiceTest {
    @Mock
    private ProjectRepository projectRepository;
    @Mock
    private ExecutionRunRepository runRepository;
    @Mock
    private ExecutionAuditEventRepository auditEventRepository;
    @Mock
    private ExecutionGateInstanceRepository gateRepository;
    @Mock
    private ExecutionRunScheduleRepository scheduleRepository;
    @Mock
    private TeamRepository teamRepository;

    @Test
    void resolveProjectTeamRefsBatchesProjectsAndTeams() {
        AuthorizationService service = new AuthorizationService(
                projectRepository,
                runRepository,
                auditEventRepository,
                gateRepository,
                scheduleRepository,
                teamRepository
        );
        UUID projectIdOne = UUID.randomUUID();
        UUID projectIdTwo = UUID.randomUUID();
        UUID teamIdOne = UUID.randomUUID();
        UUID teamIdTwo = UUID.randomUUID();

        Project projectOne = Project.builder().id(projectIdOne).teamId(teamIdOne).build();
        Project projectTwo = Project.builder().id(projectIdTwo).teamId(teamIdTwo).build();
        Team teamOne = Team.builder().id(teamIdOne).name("Core").build();
        Team teamTwo = Team.builder().id(teamIdTwo).name("Ops").build();

        when(projectRepository.findAllById(List.of(projectIdOne, projectIdTwo)))
                .thenReturn(List.of(projectOne, projectTwo));
        when(teamRepository.findAllById(List.of(teamIdOne, teamIdTwo)))
                .thenReturn(List.of(teamOne, teamTwo));

        Map<UUID, AuthorizationService.ProjectTeamRef> result = service.resolveProjectTeamRefs(Arrays.asList(
                projectIdOne,
                projectIdTwo,
                projectIdOne,
                null
        ));

        assertEquals(new AuthorizationService.ProjectTeamRef(teamIdOne, "Core"), result.get(projectIdOne));
        assertEquals(new AuthorizationService.ProjectTeamRef(teamIdTwo, "Ops"), result.get(projectIdTwo));
        verify(projectRepository).findAllById(List.of(projectIdOne, projectIdTwo));
        verify(teamRepository).findAllById(List.of(teamIdOne, teamIdTwo));
        verifyNoMoreInteractions(projectRepository, teamRepository);
    }
}
