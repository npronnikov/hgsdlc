package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelCatalogCommands;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.publication.BitbucketScmApiClient;
import ru.hgd.sdlc.application.publication.ScmApiClientRouter;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.shared.secret.SecretUnavailableException;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DisabledScmProviderUsageTest {
    private final ScmProviderConfigRepository repository = mock(ScmProviderConfigRepository.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final SystemSettingStore settings = mock(SystemSettingStore.class);
    private final SettingsRepository scmSettings = mock(SettingsRepository.class);
    private final ScmApiClientRouter registry = new ScmApiClientRouter(List.of(
            new BitbucketScmApiClient(ScmProviderTestProperties.create())));
    private final CatalogDestinationChangeGuard catalogGuard = mock(CatalogDestinationChangeGuard.class);
    private final SecretStorePort secretStore = mock(SecretStorePort.class);
    private final ScmProviderConfigReader reader = new ScmProviderConfigReader(repository, registry, secretStore);
    private final ScmProviderConfigService service = new ScmProviderConfigService(repository, registry,
            new ScmProviderLifecycleAdapter(projects, scmSettings, mock(SettingsWriteOperations.class), catalogGuard),
            reader, secretStore);

    @Test
    void savedDisabledConnectionCannotBeResolvedForUse() {
        ScmProviderConfig provider = savedGithub();
        assertThrows(ValidationException.class, () -> service.getRequired(provider.getId()));
    }

    @ParameterizedTest
    @EnumSource(RunPublishMode.class)
    void disabledConnectionBlocksRunForAllPublishModes(RunPublishMode mode) {
        ScmProviderConfig provider = savedGithub();
        Project project = project(provider);
        ProjectRepositoryEntity remote = new ProjectRepositoryEntity();
        remote.setRepoUrl("git@github.com:org/repo.git");
        ScmProviderUsageService usage = new ScmProviderUsageService(reader, new ScmGitAuthService());
        assertThrows(ValidationException.class, () -> usage.validateProjectRun(project, List.of(remote), mode));
    }

    @Test
    void prAvailabilityReturnsFalseForSavedDisabledConnection() {
        ScmProviderUsageService usage = new ScmProviderUsageService(reader, new ScmGitAuthService());
        assertFalse(usage.isPrPublishingAvailable(project(savedGithub())));
    }

    @Test
    void disabledConnectionRemainsListedWithAvailabilityFlag() {
        ScmProviderConfig provider = savedGithub();
        when(repository.findAllByOrderByNameAsc()).thenReturn(List.of(provider));
        var result = service.list();
        assertEquals(provider.getId(), result.getFirst().id());
        var json = new ObjectMapper().findAndRegisterModules().valueToTree(result.getFirst());
        assertTrue(json.path("enabled").isBoolean());
        assertFalse(json.path("enabled").booleanValue());
    }

    @Test
    void disabledConnectionCanBeDeleted() {
        ScmProviderConfig provider = savedGithub();
        service.delete(provider.getId(), "admin");
        verify(repository).delete(provider);
    }

    @Test
    void disabledConnectionCanBeChangedToEnabledType() {
        ScmProviderConfig provider = savedGithub();
        when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        assertEquals("bitbucket", service.update(provider.getId(), "Migrated", "bitbucket",
                "https://bitbucket.example.com", "bot", null).scmProvider());
        assertSame(provider, service.getRequired(provider.getId()));
    }

    @Test
    void disabledTypeCannotBeCreatedOrSavedAgain() {
        ScmProviderConfig provider = savedGithub();
        assertThrows(ValidationException.class, () -> service.create("New", "github", "https://api.github.com", "bot", "token"));
        assertThrows(ValidationException.class, () -> service.update(provider.getId(), "Saved", "github",
                "https://api.github.com", "bot", "token"));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void localGitIdentityCanChangeWhileDisabledCatalogConnectionIsPreserved() {
        ScmProviderConfig provider = savedGithub();
        selectCatalogProvider(provider.getId());

        assertDoesNotThrow(() -> updateLocalIdentity(null));

        verify(settings).upsert(SettingsService.GIT_LOCAL_IDENTITY_NAME_KEY, "New Name", "admin");
        verify(settings).upsert(SettingsService.GIT_LOCAL_IDENTITY_EMAIL_KEY, "new@example.com", "admin");
        verify(settings).upsert(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY, provider.getId().toString(), "admin");
        assertThrows(ValidationException.class, () -> service.getRequired(provider.getId()));
    }

    @Test
    void explicitlyUnchangedDisabledCatalogConnectionDoesNotBlockIdentityUpdate() {
        ScmProviderConfig provider = savedGithub();
        selectCatalogProvider(provider.getId());

        assertDoesNotThrow(() -> updateLocalIdentity(provider.getId()));

        verify(settings).upsert(SettingsService.GIT_LOCAL_IDENTITY_NAME_KEY, "New Name", "admin");
        assertThrows(ValidationException.class, () -> service.getRequired(provider.getId()));
    }

    @Test
    void differentDisabledCatalogConnectionCannotBeSelected() {
        ScmProviderConfig previous = savedGithub();
        selectCatalogProvider(previous.getId());
        ScmProviderConfig replacement = savedGithub();

        assertThrows(ValidationException.class, () -> updateLocalIdentity(replacement.getId()));

        verify(settings, never()).upsert(any(), any(), any());
    }

    @Test
    void disabledCatalogConnectionCanBeReplacedWithEnabledConnection() {
        ScmProviderConfig previous = savedGithub();
        selectCatalogProvider(previous.getId());
        ScmProviderConfig replacement = savedGithub();
        replacement.setScmProvider("bitbucket");

        assertDoesNotThrow(() -> updateLocalIdentity(replacement.getId()));

        verify(settings).upsert(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY, replacement.getId().toString(), "admin");
    }

    @Test
    void unavailableSecretDoesNotPreventSelectingEnabledCatalogConnection() {
        ScmProviderConfig provider = savedGithub();
        provider.setScmProvider("bitbucket");
        provider.setSecretRef("encdb://unavailable");
        when(secretStore.resolve(provider.getSecretRef())).thenThrow(new SecretUnavailableException("unavailable"));

        assertDoesNotThrow(() -> updateLocalIdentity(provider.getId()));
        verify(settings).upsert(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY, provider.getId().toString(), "admin");
        verifyNoInteractions(secretStore);
    }

    @Test
    void preservedCatalogConnectionMustStillExist() {
        selectCatalogProvider(UUID.randomUUID());

        assertThrows(NotFoundException.class, () -> updateLocalIdentity(null));

        verify(settings, never()).upsert(any(), any(), any());
    }

    private void selectCatalogProvider(UUID id) {
        SystemSetting selected = new SystemSetting();
        selected.setSettingValue(id.toString());
        when(settings.findSetting(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY)).thenReturn(Optional.of(selected));
    }

    private void updateLocalIdentity(UUID catalogProviderId) {
        RuntimeSettingsAssembler assembler = new RuntimeSettingsAssembler(
                settings, new SettingsNormalizer(), new AgentTemplateLoader(), service, event -> {}, catalogGuard,
                mock(CodingAgentModelCatalogCommands.class), "standalone");
        assembler.updateCatalogSettings(null, null, null, null, null, null, null, null, null,
                catalogProviderId, "New Name", "new@example.com", "admin");
    }

    private Project project(ScmProviderConfig provider) {
        Project project = new Project();
        project.setId(UUID.randomUUID());
        project.setScmProviderId(provider.getId());
        return project;
    }

    private ScmProviderConfig savedGithub() {
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setId(UUID.randomUUID());
        provider.setName("Previously configured GitHub");
        provider.setScmProvider("github");
        provider.setApiBaseUrl("https://api.github.com");
        provider.setUsername("bot");
        provider.setApiToken("token");
        when(repository.findById(provider.getId())).thenReturn(Optional.of(provider));
        return provider;
    }
}
