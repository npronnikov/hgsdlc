package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

class RuntimeSettingsAssemblerTest {

    @Test
    void listAvailablePublishModesIncludesDirectPushInRunLaunchContext() {
        SystemSettingStore store = Mockito.mock(SystemSettingStore.class);
        SettingsNormalizer normalizer = new SettingsNormalizer();
        AgentTemplateLoader loader = new AgentTemplateLoader();
        Mockito.when(store.findSetting(SettingsService.CATALOG_SCM_API_BASE_URL_KEY))
                .thenReturn(Optional.of(new SystemSetting(
                        SettingsService.CATALOG_SCM_API_BASE_URL_KEY,
                        "https://api.github.com",
                        Instant.now(),
                        "tester"
                )));
        Mockito.when(store.findSetting(SettingsService.CATALOG_SCM_API_TOKEN_KEY))
                .thenReturn(Optional.of(new SystemSetting(
                        SettingsService.CATALOG_SCM_API_TOKEN_KEY,
                        "token",
                        Instant.now(),
                        "tester"
                )));

        RuntimeSettingsAssembler assembler = new RuntimeSettingsAssembler(store, normalizer, loader);
        List<SettingsService.PublishModeOption> options = assembler.listAvailablePublishModes("run_launch");

        Assertions.assertTrue(options.stream().anyMatch(o -> "direct_push".equals(o.value())));
        Assertions.assertTrue(options.stream().anyMatch(o -> "branch".equals(o.value())));
    }
}
