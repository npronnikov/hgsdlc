package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.settings.port.out.FirstRunCatalogReader;
import ru.hgd.sdlc.application.settings.result.ScmProviderConfigResult;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FirstRunSetupQueryTest {
    private final SystemSettingStore settings = mock(SystemSettingStore.class);
    private final ScmProviderConfigService providers = mock(ScmProviderConfigService.class);
    private final FirstRunCatalogReader catalog = mock(FirstRunCatalogReader.class);
    private final FirstRunSetupQuery query = new FirstRunSetupQuery(settings, providers, catalog);

    @Test
    void implicitAgentAndDisabledProviderDoNotCountAsConfigured() {
        var disabled = mock(ScmProviderConfigResult.class);
        when(providers.list()).thenReturn(List.of(disabled));
        when(settings.getRuntimeCodingAgent()).thenReturn("qwen");
        when(catalog.read("qwen")).thenReturn(new FirstRunCatalogReader.Status(true, false));

        assertThat(query.read()).isEqualTo(new FirstRunSetupQuery.Status(false, false, true, false));
    }

    @Test
    void savedAgentNeedsADefaultModelAndNonemptyCatalogMayHaveNoCompatibleFlow() {
        var enabled = mock(ScmProviderConfigResult.class);
        when(enabled.enabled()).thenReturn(true);
        when(providers.list()).thenReturn(List.of(enabled));
        when(settings.getRuntimeCodingAgentSetting()).thenReturn(Optional.of(
                SystemSetting.builder().settingValue("codex").build()));
        when(settings.getRuntimeCodingAgent()).thenReturn("codex");
        when(catalog.read("codex")).thenReturn(new FirstRunCatalogReader.Status(false, false));

        assertThat(query.read()).isEqualTo(new FirstRunSetupQuery.Status(true, false, false, false));
        when(settings.getDefaultCodingModel()).thenReturn("default-model");
        assertThat(query.read()).isEqualTo(new FirstRunSetupQuery.Status(true, true, false, false));
    }
}
