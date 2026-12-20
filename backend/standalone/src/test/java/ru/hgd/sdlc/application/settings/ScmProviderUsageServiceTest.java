package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

class ScmProviderUsageServiceTest {

    @Test
    void runLaunchRequiresProjectScmProvider() {
        ScmProviderUsageService service = service();
        Project project = project(null);

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.validateProjectRun(
                project,
                List.of(repository("main", "git@example.com:org/repo.git")),
                RunPublishMode.BRANCH
        ));

        Assertions.assertEquals("SCM provider must be selected for project before launching a run", ex.getMessage());
    }

    @Test
    void sshRunLaunchDoesNotRequireApiTokenForBranchMode() {
        UUID providerId = UUID.randomUUID();
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        Mockito.when(providerService.getRequired(providerId)).thenReturn(provider("", ""));
        ScmProviderUsageService service = new ScmProviderUsageService(providerService, new ScmGitAuthService());

        Assertions.assertDoesNotThrow(() -> service.validateProjectRun(
                project(providerId),
                List.of(repository("main", "git@example.com:org/repo.git")),
                RunPublishMode.BRANCH
        ));
    }

    @Test
    void httpsRunLaunchRequiresUsernameAndToken() {
        UUID providerId = UUID.randomUUID();
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        Mockito.when(providerService.getRequired(providerId)).thenReturn(provider("", ""));
        ScmProviderUsageService service = new ScmProviderUsageService(providerService, new ScmGitAuthService());

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.validateProjectRun(
                project(providerId),
                List.of(repository("main", "https://example.com/org/repo.git")),
                RunPublishMode.BRANCH
        ));

        Assertions.assertEquals("SCM username and API token are required for HTTPS repository URL", ex.getMessage());
    }

    @Test
    void prRunLaunchRequiresApiTokenEvenForSshRepository() {
        UUID providerId = UUID.randomUUID();
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        Mockito.when(providerService.getRequired(providerId)).thenReturn(provider("", ""));
        ScmProviderUsageService service = new ScmProviderUsageService(providerService, new ScmGitAuthService());

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.validateProjectRun(
                project(providerId),
                List.of(repository("main", "git@example.com:org/repo.git")),
                RunPublishMode.PR
        ));

        Assertions.assertEquals("API base URL and API token are required for PR publishing", ex.getMessage());
    }

    @Test
    void prAvailabilityUsesSelectedProjectProviderCredentials() {
        UUID providerId = UUID.randomUUID();
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        Mockito.when(providerService.getRequired(providerId)).thenReturn(provider("git-user", "token"));
        ScmProviderUsageService service = new ScmProviderUsageService(providerService, new ScmGitAuthService());

        Assertions.assertTrue(service.isPrPublishingAvailable(project(providerId)));
    }

    @Test
    void prAvailabilityRejectsIncompleteSelectedProjectProvider() {
        UUID providerId = UUID.randomUUID();
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        Mockito.when(providerService.getRequired(providerId)).thenReturn(provider("git-user", ""));
        ScmProviderUsageService service = new ScmProviderUsageService(providerService, new ScmGitAuthService());

        Assertions.assertFalse(service.isPrPublishingAvailable(project(providerId)));
    }

    @Test
    void prAvailabilityRejectsUnavailableSecret() {
        UUID providerId = UUID.randomUUID();
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        Mockito.when(providerService.getRequired(providerId))
                .thenThrow(new ValidationException("SCM API token is unavailable"));
        ScmProviderUsageService service = new ScmProviderUsageService(providerService, new ScmGitAuthService());

        Assertions.assertFalse(service.isPrPublishingAvailable(project(providerId)));
    }

    @Test
    void validateProjectPublishModeAcceptsCompleteSelectedProvider() {
        UUID providerId = UUID.randomUUID();
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        ScmProviderConfig provider = provider("git-user", "token");
        Mockito.when(providerService.getRequired(providerId)).thenReturn(provider);
        ScmProviderUsageService service = new ScmProviderUsageService(providerService, new ScmGitAuthService());

        Assertions.assertSame(provider, service.validateProjectPublishMode(project(providerId), RunPublishMode.PR));
    }

    private ScmProviderUsageService service() {
        return new ScmProviderUsageService(Mockito.mock(ScmProviderConfigReader.class), new ScmGitAuthService());
    }

    private Project project(UUID scmProviderId) {
        Project project = new Project();
        project.setId(UUID.randomUUID());
        project.setName("Project");
        project.setScmProviderId(scmProviderId);
        return project;
    }

    private ProjectRepositoryEntity repository(String alias, String repoUrl) {
        ProjectRepositoryEntity repository = new ProjectRepositoryEntity();
        repository.setId(UUID.randomUUID());
        repository.setAlias(alias);
        repository.setRepoUrl(repoUrl);
        repository.setDefaultBranch("main");
        repository.setCreatedAt(Instant.now());
        repository.setUpdatedAt(Instant.now());
        return repository;
    }

    private ScmProviderConfig provider(String username, String token) {
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setId(UUID.randomUUID());
        provider.setName("GitHub");
        provider.setScmProvider("github");
        provider.setApiBaseUrl("https://api.github.com");
        provider.setUsername(username);
        provider.setApiToken(token);
        return provider;
    }
}
