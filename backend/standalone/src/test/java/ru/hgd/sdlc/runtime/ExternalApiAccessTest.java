package ru.hgd.sdlc.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.Optional;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import ru.hgd.sdlc.adapters.rest.external.ExternalApiAccess;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

class ExternalApiAccessTest {
    private final ApiKeyQueryUseCase keys = mock(ApiKeyQueryUseCase.class);
    private final ApiKeyEntity key = mock(ApiKeyEntity.class);
    private final ApiKeyAuthFilter filter = new ApiKeyAuthFilter(keys, null);

    private final UserIdentityQueries users = mock(UserIdentityQueries.class);
    private final ProjectAccess projects = mock(ProjectAccess.class);
    private final RunAccess runs = mock(RunAccess.class);
    private final RuntimeReadViews runtime = mock(RuntimeReadViews.class);
    private final ExternalApiAccess access = new ExternalApiAccess(users, projects, runs, runtime);
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final UUID c = UUID.randomUUID();

    @Test
    void systemAllowsOnlyLaunchAndSingleRunStatus() throws Exception {
        when(keys.checkApiKey("fixture")).thenReturn(ApiKeyAuthentication.authenticated(key));
        when(key.getKeyType()).thenReturn(ApiKeyActor.Type.SYSTEM);
        String run = "/runs/" + UUID.randomUUID();
        assertThat(authorized("POST", "/runs/launch")).isTrue();
        assertThat(authorized("GET", run)).isTrue();
        for (String path : java.util.List.of("/projects", "/flows", "/gates/inbox", run + "/log",
                run + "/events", "/gates/" + a + "/artifacts/" + b + "/download", "/future")) {
            assertThat(authorized("GET", path)).as(path).isFalse();
        }
        assertThat(authorized("POST", "/gates/" + a + "/approve")).isFalse();
        assertThat(authorized("POST", run)).isFalse();
        assertThat(authorized("POST", run + "/cancel")).isFalse();
        assertThat(authorized("GET", "/runs/launch")).isFalse();
        when(key.getKeyType()).thenReturn(ApiKeyActor.Type.USER);
        assertThat(authorized("GET", "/projects")).isTrue();
    }

    private boolean authorized(String method, String path) throws Exception {
        SecurityContextHolder.clearContext();
        var request = new MockHttpServletRequest(method, "/api/external/v1" + path);
        request.addHeader("Authorization", "ApiKey fixture");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_API_KEY".equals(a.getAuthority()));
    }

    @Test
    void liveActorAndScopeCheckedAgainOnReplay() {
        var user = new User();
        user.setId(UUID.randomUUID());
        user.setEnabled(true);
        when(key.getAllowedProjectIds()).thenReturn(Set.of(a.toString(), b.toString()));
        when(key.getKeyType()).thenReturn(ApiKeyActor.Type.USER);
        when(key.getActorUserId()).thenReturn(user.getId());
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        var principal = new ApiKeyPrincipal(key);
        var actor = access.actor(principal);
        access.requireLaunch(actor, a);
        verify(projects).requireLaunchFromRunConsole(a, user);
        when(projects.requireLaunchFromRunConsole(b, user)).thenThrow(new ForbiddenException("denied"));
        assertThatThrownBy(() -> access.requireLaunch(actor, b)).isInstanceOf(ForbiddenException.class);
        when(projects.requireLaunchFromRunConsole(a, user)).thenThrow(new ForbiddenException("role changed"));
        assertThatThrownBy(() -> access.requireLaunch(access.actor(principal), a)).isInstanceOf(ForbiddenException.class);
        var foreign = mock(RunView.class);
        when(foreign.projectId()).thenReturn(c);
        when(runs.requireRunViewSnapshot(c, user)).thenReturn(foreign);
        assertThatThrownBy(() -> access.requireRun(actor, c)).isInstanceOf(NotFoundException.class);
        user.setEnabled(false);
        assertThatThrownBy(() -> access.actor(principal))
                .isInstanceOf(org.springframework.security.authentication.BadCredentialsException.class);
        when(key.getKeyType()).thenReturn(ApiKeyActor.Type.SYSTEM);
        when(key.getActorUserId()).thenReturn(null);
        var system = access.actor(principal);
        access.requireLaunch(system, b);
        when(runtime.findRunView(c)).thenReturn(foreign);
        assertThatThrownBy(() -> access.requireRun(system, c)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> access.requireGate(system, a)).isInstanceOf(ForbiddenException.class);
        verify(runs, never()).requireGateRespondSnapshot(any(), any());
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void apiKeyNeverAuthenticatesSettings() throws Exception {
        when(keys.checkApiKey("fixture")).thenReturn(ApiKeyAuthentication.authenticated(key));
        var request = new MockHttpServletRequest("GET", "/api/settings/api-keys");
        request.addHeader("Authorization", "ApiKey fixture");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities()).isEmpty();
    }
}
