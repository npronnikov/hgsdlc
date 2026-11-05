package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V07: SCM name/username 255, api_base_url 1024 — structured violations
 * до записи; api_token не отражается в сообщениях.
 */
class ScmProviderConfigServiceStorageTest {

    private final ScmProviderConfigRepository repository = mock(ScmProviderConfigRepository.class);
    private final ScmProviderRegistry registry = mock(ScmProviderRegistry.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final SystemSettingStore settings = mock(SystemSettingStore.class);
    private final ScmProviderConfigService service =
            new ScmProviderConfigService(repository, registry, projects, settings);

    private void stubRegistry() {
        when(registry.normalizeScmProvider(anyString())).thenReturn("github");
        when(registry.normalizeScmApiBaseUrl(eq("github"), any())).thenAnswer(inv -> inv.getArgument(1));
        when(repository.findByNameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(ScmProviderConfig.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void fieldsAtLimitsAreAccepted() {
        stubRegistry();
        service.create("n".repeat(255), "github", "https://api.github.com", "u".repeat(255), "SENTINEL-token");
        verify(repository).saveAndFlush(any(ScmProviderConfig.class));
    }

    @Test
    void nameOverLimitRejectedWithoutSave() {
        stubRegistry();
        assertThatThrownBy(() -> service.create("n".repeat(256), "github", null, null, "SENTINEL-token"))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo("max_length");
                    assertThat(violation.path()).isEqualTo("/name");
                    // секрет не попадает в проекцию ошибки
                    assertThat(ex.getMessage()).doesNotContain("SENTINEL");
                });
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void usernameOverLimitRejectedWithoutSave() {
        stubRegistry();
        assertThatThrownBy(() -> service.create("ok", "github", null, "u".repeat(256), "SENTINEL-token"))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/username"));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void apiBaseUrlOverLimitRejectedWithoutSave() {
        stubRegistry();
        assertThatThrownBy(() -> service.create("ok", "github", "https://x/" + "p".repeat(1024), null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.getViolations().get(0).code()).isEqualTo("max_length");
                    assertThat(ex.getViolations().get(0).path()).isEqualTo("/api_base_url");
                });
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void updateOverLimitRejectedWithoutSave() {
        stubRegistry();
        ScmProviderConfig existing = new ScmProviderConfig();
        existing.setId(UUID.randomUUID());
        existing.setName("ok");
        existing.setScmProvider("github");
        when(repository.findById(existing.getId())).thenReturn(Optional.of(existing));
        assertThatThrownBy(() -> service.update(existing.getId(), "n".repeat(256), "github",
                null, null, "SENTINEL-token"))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/name"));
        verify(repository, never()).saveAndFlush(any());
    }
}
