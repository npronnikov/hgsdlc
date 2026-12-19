package ru.hgd.sdlc.runtime.events;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.adapters.rest.events.RunStreamAccess;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RunStreamAccessTest {
    private final AuthQueryUseCase auth = mock(AuthQueryUseCase.class);
    private final AuthorizationService authorization = mock(AuthorizationService.class);
    private final ProjectAccess projectAccess = mock(ProjectAccess.class);
    private final SettingsRepository settings = mock(SettingsRepository.class);
    private final UUID project = UUID.randomUUID();
    private final UUID team = UUID.randomUUID();
    private final User actor = User.builder().id(UUID.randomUUID()).enabled(true).teamId(team).teamRole(TeamRole.DEV).build();
    private RunStreamAccess access;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        when(settings.findById(RunStreamAccess.ENABLED_KEY)).thenReturn(Optional.of(SystemSetting.builder().settingValue("true").build()));
        when(authorization.requireTeamId(actor)).thenReturn(team);
        when(projectAccess.listAccessibleProjects(actor)).thenReturn(List.of(Project.builder().id(project).teamId(team).build()));
        when(auth.authenticate("credential")).thenReturn(actor);
        access = new RunStreamAccess(auth, authorization, projectAccess, mock(ObjectProvider.class), mock(OidcUserResolver.class), settings);
    }

    @AfterEach
    void close() {
        access.close();
    }

    @Test
    void sharedCredentialRevalidatedOnceAndRevocationInvalidatesEveryConnection() throws Exception {
        assertTrue(access.enabled());
        try (var first = access.acquire(actor, "Bearer credential"); var second = access.acquire(actor, "Bearer credential")) {
            assertTrue(first.scope().allows(project, team));
            assertFalse(first.scope().allows(UUID.randomUUID(), team));
            assertTrue(second.active());
            verify(projectAccess, times(1)).listAccessibleProjects(actor);
            var invalidated = new CountDownLatch(2);
            first.onInvalidation(invalidated::countDown);
            second.onInvalidation(invalidated::countDown);
            when(auth.authenticate("credential")).thenReturn(null);
            assertTrue(invalidated.await(6, TimeUnit.SECONDS));
            assertFalse(first.active());
            assertFalse(second.active());
            verify(auth, times(1)).authenticate("credential");
        }
    }

    @Test
    void changingProjectScopeInvalidatesPendingFramesEvenWithoutRunEvents() throws Exception {
        assertTrue(access.enabled());
        try (var handle = access.acquire(actor, "Bearer credential")) {
            var invalidated = new CountDownLatch(1);
            handle.onInvalidation(invalidated::countDown);
            when(projectAccess.listAccessibleProjects(actor)).thenReturn(List.of());
            assertTrue(invalidated.await(6, TimeUnit.SECONDS));
            assertFalse(handle.active());
        }
    }

    @Test
    void sharedDatabaseSwitchDefaultsOffAndInvalidatesOpenConnectionsOnDisable() throws Exception {
        assertTrue(access.enabled());
        try (var handle = access.acquire(actor, "Bearer credential")) {
            var invalidated = new CountDownLatch(1);
            handle.onInvalidation(invalidated::countDown);
            when(settings.findById(RunStreamAccess.ENABLED_KEY)).thenReturn(Optional.empty());
            assertTrue(invalidated.await(6, TimeUnit.SECONDS));
            assertFalse(access.enabled());
            assertFalse(handle.active());
        }
    }
}
