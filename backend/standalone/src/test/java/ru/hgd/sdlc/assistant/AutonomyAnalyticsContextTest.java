package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.*;
import ru.hgd.sdlc.application.assistant.service.ProjectPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.RunContextFetcher;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.ProjectAuthorization;
import ru.hgd.sdlc.application.project.port.in.ProjectAutonomyQueryUseCase;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.query.GetProjectAutonomyQuery;
import ru.hgd.sdlc.application.project.result.ProjectAutonomyResult;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.project.Project;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutonomyAnalyticsContextTest {
    @Test
    void memberAutonomyReadsOtherTeamAndSelectedPeriodWithoutGenericProjectAccess() {
        UUID projectId = UUID.randomUUID(), teamId = UUID.randomUUID();
        var projects = mock(ProjectRepository.class);
        when(projects.findById(projectId)).thenReturn(Optional.of(Project.builder().id(projectId).teamId(teamId).build()));
        var projectAccess = new ProjectAuthorization(projects, null);
        var authorization = new AuthorizationService(projects, null, null, null, null, null, projectAccess, org.mockito.Mockito.mock(ru.hgd.sdlc.application.authz.GateVisibility.class));
        var member = User.builder().id(UUID.randomUUID()).teamRole(TeamRole.TEAM_MEMBER).teamId(UUID.randomUUID()).enabled(true).build();
        var query = mock(ProjectAutonomyQueryUseCase.class);
        when(query.getAutonomy(new GetProjectAutonomyQuery(projectId, "7d")))
                .thenReturn(new ProjectAutonomyResult(projectId, null, null, List.of()));
        var resolver = new ProjectPageContextResolver(projectAccess, query, null, null, null, new ObjectMapper());
        var context = new ChatContext("Explain", new ChatContext.UiContext(AssistantScreen.AUTONOMY, "/analytics", "view", "7d"),
                List.of(new ChatContext.EntityId("PROJECT", projectId.toString())));
        var fetcher = new RunContextFetcher(authorization, projectAccess, null, null, new ObjectMapper());
        assertThat(fetcher.authorizeAndCollect(context, member).projectsById()).isEmpty();
        assertThat(resolver.resolve(AssistantScreen.AUTONOMY, context, member)).hasSize(1);
        assertThatThrownBy(() -> projectAccess.requireProjectView(projectId, member))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.NotFoundException.class);
        verify(query, times(1)).getAutonomy(new GetProjectAutonomyQuery(projectId, "7d"));
    }
}
