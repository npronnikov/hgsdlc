package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.project.ProjectCommitSettingsService;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GateCommitIdentityResolverTest {
    private final ProjectCommitSettingsService projects = mock(ProjectCommitSettingsService.class);
    private final RunGitIdentitySettings settings = mock(RunGitIdentitySettings.class);
    private final UserAccountPolicy users = new UserAccountPolicy();
    private final UUID projectId = UUID.randomUUID();

    @Test
    void platformUserUsesSavedLoginLiterallyWithTechnicalCommitter() {
        when(projects.get(projectId)).thenReturn(new ProjectCommitSettingsService.Result(GateCommitIdentityMode.PLATFORM_USER, 1));
        when(settings.runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("Local Git", "local@example.com"));

        var identity = new GateCommitIdentityResolver(projects, settings, users).resolve(projectId, "Alice_QA.2");

        assertEquals(GateCommitIdentityMode.PLATFORM_USER, identity.mode());
        assertEquals("Alice_QA.2", identity.authorName());
        assertEquals("Alice_QA.2@hgsdlc.com", identity.authorEmail());
        assertEquals("Local Git", identity.committerName());
        assertEquals("local@example.com", identity.committerEmail());
    }

    @Test
    void technicalModeAndAutomaticApprovalUseEffectiveLocalGitIdentity() {
        when(projects.get(projectId)).thenReturn(new ProjectCommitSettingsService.Result(GateCommitIdentityMode.TECHNICAL, 1),
                new ProjectCommitSettingsService.Result(GateCommitIdentityMode.PLATFORM_USER, 2));
        when(settings.runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("Local Git", "local@example.com"));
        var resolver = new GateCommitIdentityResolver(projects, settings, users);

        for (var identity : new GateCommitIdentityResolver.ApprovalIdentity[] {
                resolver.resolve(projectId, "alice"), resolver.resolve(projectId, null) }) {
            assertEquals(GateCommitIdentityMode.TECHNICAL, identity.mode());
            assertEquals("Local Git", identity.authorName());
            assertEquals("local@example.com", identity.authorEmail());
            assertEquals(identity.authorName(), identity.committerName());
            assertEquals(identity.authorEmail(), identity.committerEmail());
        }
    }

    @Test
    void invalidLegacyLoginFailsExplicitly() {
        when(projects.get(projectId)).thenReturn(new ProjectCommitSettingsService.Result(GateCommitIdentityMode.PLATFORM_USER, 1));
        when(settings.runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("Local Git", "local@example.com"));

        assertThrows(ValidationException.class,
                () -> new GateCommitIdentityResolver(projects, settings, users).resolve(projectId, "legacy name"));
    }

    @Test
    void technicalModeAllowsLegacyHyphenButRejectsInjectedTrailerBeforeTakeoverGit() {
        when(projects.get(projectId)).thenReturn(new ProjectCommitSettingsService.Result(GateCommitIdentityMode.TECHNICAL, 1));
        when(settings.runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("Local Git", "local@example.com"));
        var resolver = new GateCommitIdentityResolver(projects, settings, users);

        assertEquals(GateCommitIdentityMode.TECHNICAL, resolver.resolve(projectId, "legacy-user").mode());
        assertThrows(ValidationException.class,
                () -> resolver.resolve(projectId, "legacy\nInjected-Trailer: yes"));
    }
}
