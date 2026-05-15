package ru.hgd.sdlc.application.settings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

class SettingsServiceTest {

    private SettingsService newService(SettingsRepository repository) {
        SettingsNormalizer normalizer = new SettingsNormalizer();
        AgentTemplateLoader agentTemplateLoader = new AgentTemplateLoader();
        SystemSettingStore systemSettingStore = new SystemSettingStore(repository, normalizer, agentTemplateLoader);
        RuntimeSettingsAssembler runtimeSettingsAssembler = new RuntimeSettingsAssembler(systemSettingStore, normalizer, agentTemplateLoader);
        return new SettingsService(systemSettingStore, runtimeSettingsAssembler);
    }

    @Test
    void defaultAgentInitCommandsMatchConfiguredBootstrapPrompts() {
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString())).thenReturn(Optional.empty());

        SettingsService service = newService(repository);

        Assertions.assertEquals(
                "qwen -p \"/init\" --approval-mode yolo",
                service.getRuntimeAgentInitCommand("qwen")
        );
        Assertions.assertEquals(
                "claude -p \"/init\" --permission-mode acceptEdits",
                service.getRuntimeAgentInitCommand("claude")
        );
        Assertions.assertEquals(
                "gigacode -p \"/init\" --approval-mode auto-edit",
                service.getRuntimeAgentInitCommand("gigacode")
        );
    }

    @Test
    void autoInitWhenNoRuleIsPersistedAndReturnedInRuntimeSettings() {
        Map<String, SystemSetting> storage = new HashMap<>();
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString()))
                .thenAnswer((invocation) -> Optional.ofNullable(storage.get(invocation.getArgument(0))));
        Mockito.when(repository.findAll())
                .thenAnswer((invocation) -> new ArrayList<>(storage.values()));
        Mockito.when(repository.save(Mockito.any(SystemSetting.class)))
                .thenAnswer((invocation) -> {
                    SystemSetting setting = invocation.getArgument(0);
                    storage.put(setting.getSettingKey(), setting);
                    return setting;
                });

        SettingsService service = newService(repository);
        service.updateRuntimeSettings(
                "/tmp/workspace",
                "qwen",
                900,
                false,
                "en",
                "qwen --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen init",
                true,
                "",
                false,
                "tester"
        );

        String key = SettingsService.AGENT_AUTO_INIT_WHEN_NO_RULE_KEY_PREFIX + "qwen";
        Assertions.assertEquals("true", storage.get(key).getSettingValue());
        Assertions.assertTrue(service.isRuntimeAgentAutoInitWhenNoRule("qwen"));
        Assertions.assertTrue(service.getRuntimeSettings().autoInitWhenNoRule());
    }

    @Test
    void autoInitWhenNoRuleKeepsPreviousValueWhenUpdateInputIsNull() {
        Map<String, SystemSetting> storage = new HashMap<>();
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString()))
                .thenAnswer((invocation) -> Optional.ofNullable(storage.get(invocation.getArgument(0))));
        Mockito.when(repository.findAll())
                .thenAnswer((invocation) -> new ArrayList<>(storage.values()));
        Mockito.when(repository.save(Mockito.any(SystemSetting.class)))
                .thenAnswer((invocation) -> {
                    SystemSetting setting = invocation.getArgument(0);
                    storage.put(setting.getSettingKey(), setting);
                    return setting;
                });

        SettingsService service = newService(repository);
        service.updateRuntimeSettings(
                "/tmp/workspace",
                "qwen",
                900,
                false,
                "en",
                "qwen --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen init",
                true,
                "",
                false,
                "tester"
        );

        service.updateRuntimeSettings(
                "/tmp/workspace",
                "qwen",
                900,
                null,
                "en",
                "qwen --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen init",
                null,
                "",
                false,
                "tester"
        );

        Assertions.assertTrue(service.isRuntimeAgentAutoInitWhenNoRule("qwen"));
        Assertions.assertTrue(service.getRuntimeSettings().autoInitWhenNoRule());
    }

    @Test
    void allowParallelRunsIsPersistedAndReturnedInRuntimeSettings() {
        Map<String, SystemSetting> storage = new HashMap<>();
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString()))
                .thenAnswer((invocation) -> Optional.ofNullable(storage.get(invocation.getArgument(0))));
        Mockito.when(repository.findAll())
                .thenAnswer((invocation) -> new ArrayList<>(storage.values()));
        Mockito.when(repository.save(Mockito.any(SystemSetting.class)))
                .thenAnswer((invocation) -> {
                    SystemSetting setting = invocation.getArgument(0);
                    storage.put(setting.getSettingKey(), setting);
                    return setting;
                });

        SettingsService service = newService(repository);
        service.updateRuntimeSettings(
                "/tmp/workspace",
                "qwen",
                900,
                true,
                "en",
                "qwen --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen init",
                true,
                "",
                false,
                "tester"
        );

        Assertions.assertEquals("true", storage.get(SettingsService.ALLOW_PARALLEL_RUNS_KEY).getSettingValue());
        Assertions.assertTrue(service.isAllowParallelRuns());
        Assertions.assertTrue(service.getRuntimeSettings().allowParallelRuns());
    }
}
