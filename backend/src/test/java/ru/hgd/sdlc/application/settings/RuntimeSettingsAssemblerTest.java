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
    void listAvailablePublishModesReturnsAllModesWithEnabledFlagsForRunLaunchContext() {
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

        Assertions.assertEquals(List.of("branch", "direct_push", "pr", "local"),
                options.stream().map(SettingsService.PublishModeOption::code).toList());
        Assertions.assertTrue(options.stream().anyMatch(o -> "branch".equals(o.code()) && "Branch".equals(o.label()) && o.enabled()));
        Assertions.assertTrue(options.stream().anyMatch(o -> "direct_push".equals(o.code()) && "Direct push".equals(o.label()) && o.enabled()));
        Assertions.assertTrue(options.stream().anyMatch(o -> "pr".equals(o.code()) && "PR".equals(o.label()) && o.enabled()));
        Assertions.assertTrue(options.stream().anyMatch(o -> "local".equals(o.code()) && "Local".equals(o.label()) && !o.enabled()));
    }

    @Test
    void listAvailablePublishModesUsesLocalOnlyInDebugContext() {
        SystemSettingStore store = Mockito.mock(SystemSettingStore.class);
        SettingsNormalizer normalizer = new SettingsNormalizer();
        AgentTemplateLoader loader = new AgentTemplateLoader();

        RuntimeSettingsAssembler assembler = new RuntimeSettingsAssembler(store, normalizer, loader);
        List<SettingsService.PublishModeOption> options = assembler.listAvailablePublishModes("debug");

        Assertions.assertEquals(List.of("local", "branch", "direct_push", "pr"),
                options.stream().map(SettingsService.PublishModeOption::code).toList());
        Assertions.assertTrue(options.stream().anyMatch(o -> "local".equals(o.code()) && o.enabled()));
        Assertions.assertTrue(options.stream().anyMatch(o -> "branch".equals(o.code()) && o.enabled()));
        Assertions.assertTrue(options.stream().anyMatch(o -> "direct_push".equals(o.code()) && !o.enabled()));
        Assertions.assertTrue(options.stream().anyMatch(o -> "pr".equals(o.code()) && !o.enabled()));
    }

    @Test
    void runPublishModeEnumExposesCodeAndLabel() {
        Assertions.assertAll(
                () -> Assertions.assertEquals("branch", ru.hgd.sdlc.domain.execution.RunPublishMode.BRANCH.apiValue()),
                () -> Assertions.assertEquals("Branch", ru.hgd.sdlc.domain.execution.RunPublishMode.BRANCH.label()),
                () -> Assertions.assertEquals("direct_push", ru.hgd.sdlc.domain.execution.RunPublishMode.DIRECT_PUSH.apiValue()),
                () -> Assertions.assertEquals("Direct push", ru.hgd.sdlc.domain.execution.RunPublishMode.DIRECT_PUSH.label()),
                () -> Assertions.assertEquals("pr", ru.hgd.sdlc.domain.execution.RunPublishMode.PR.apiValue()),
                () -> Assertions.assertEquals("PR", ru.hgd.sdlc.domain.execution.RunPublishMode.PR.label()),
                () -> Assertions.assertEquals("local", ru.hgd.sdlc.domain.execution.RunPublishMode.LOCAL.apiValue()),
                () -> Assertions.assertEquals("Local", ru.hgd.sdlc.domain.execution.RunPublishMode.LOCAL.label())
        );
    }
}
