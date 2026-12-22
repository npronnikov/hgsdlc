package ru.hgd.sdlc.application.settings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelCatalogCommands;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

class SettingsServiceTest {

    private SettingsService newService(SettingsRepository repository) {
        SettingsNormalizer normalizer = new SettingsNormalizer();
        AgentTemplateLoader agentTemplateLoader = new AgentTemplateLoader();
        SystemSettingStore systemSettingStore = new SystemSettingStore(repository, normalizer, agentTemplateLoader,
                new AgentWorkspaceSettings(repository, normalizer, agentTemplateLoader), new SettingsWriteOperations(repository, repository, event -> {}));
        var catalogGuard = new CatalogDestinationChangeGuard(Mockito.mock(CatalogPublicationStateStore.class));
        RuntimeSettingsAssembler runtimeSettingsAssembler = new RuntimeSettingsAssembler(systemSettingStore, normalizer,
                agentTemplateLoader, Mockito.mock(ScmProviderConfigService.class), event -> {}, catalogGuard,
                Mockito.mock(CodingAgentModelCatalogCommands.class), "standalone");
        return new SettingsService(
                systemSettingStore,
                runtimeSettingsAssembler,
                Mockito.mock(PublishModeAvailabilityService.class)
        );
    }

    @Test
    void codexValidatesActiveSettingsBeforeSavingOrEnablingThem() {
        var rows = new HashMap<String, SystemSetting>();
        var repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString())).thenAnswer(call -> Optional.ofNullable(rows.get(call.getArgument(0))));
        Mockito.when(repository.findAll()).thenAnswer(call -> new ArrayList<>(rows.values()));
        Mockito.when(repository.save(Mockito.any(SystemSetting.class))).thenAnswer(call -> {
            SystemSetting row = call.getArgument(0);
            rows.put(row.getSettingKey(), row);
            return row;
        });
        var service = newService(repository);
        var template = service.getRuntimeAgentSettingsJsonTemplate("codex");
        service.updateRuntimeSettings(codexSettings(template, true));
        for (String invalid : java.util.List.of("{\"env\":{\"OPENAI_API_KEY\":\"private-value\"}}",
                "{\"approval\":{}}", "{\"context\":{}}", "{\"mcp_servers\":{}}", "{\"mcp_servers.test\":{}}",
                "null", "[]", "{} {}", "{private-value")) {
            var failure = Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                    () -> service.updateRuntimeSettings(codexSettings(invalid, null)));
            Assertions.assertFalse(failure.getMessage().contains("private-value"));
            Assertions.assertEquals(template, service.getRuntimeAgentSettingsJson("codex"));
        }
        service.updateRuntimeSettings(codexSettings("{\"env\":{}}", false));
        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(codexSettings(null, true)));
        service.updateRuntimeSettings(codexSettings("", true));
    }

    private UpdateRuntimeSettingsCommand codexSettings(String json, Boolean enabled) {
        return new UpdateRuntimeSettingsCommand(null, "codex", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, json, enabled, null, null, null, "tester");
    }

    @Test
    void localGitIdentityUsesEffectiveDefaultsWithoutStoredRows() {
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString())).thenReturn(Optional.empty());
        Mockito.when(repository.findAll()).thenReturn(java.util.List.of());

        SettingsService.RuntimeSettings settings = newService(repository).getRuntimeSettings();

        Assertions.assertEquals("hgsdlc", settings.localGitUsername());
        Assertions.assertEquals("hgsdlc@sdlc.com", settings.localGitEmail());
    }

    @Test
    void defaultAgentLaunchCommandsStartAcpServers() {
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString())).thenReturn(Optional.empty());

        SettingsService service = newService(repository);

        Assertions.assertEquals(
                "qwen --acp",
                service.getRuntimeAgentLaunchCommand("qwen")
        );
        Assertions.assertEquals(
                "npx -y @agentclientprotocol/claude-agent-acp",
                service.getRuntimeAgentLaunchCommand("claude")
        );
        Assertions.assertEquals(
                "npx -y @agentclientprotocol/codex-acp",
                service.getRuntimeAgentLaunchCommand("codex")
        );
        Assertions.assertEquals(
                "gigacode --acp",
                service.getRuntimeAgentLaunchCommand("gigacode")
        );
    }

    @Test
    void runtimeSettingsJsonOmitsRulesPolicy() throws Exception {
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
                null,
                900,
                false,
                "en",
                "qwen --acp",
                "",
                false,
                "tester"
        );

        String json = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .writeValueAsString(service.getRuntimeSettings());
        Assertions.assertFalse(json.contains("rules_policy"));
        Assertions.assertFalse(json.contains("agent_init_command"));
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
                null,
                900,
                true,
                "en",
                "qwen --acp",
                "",
                false,
                "tester"
        );

        Assertions.assertEquals("true", storage.get(SettingsService.ALLOW_PARALLEL_RUNS_KEY).getSettingValue());
        Assertions.assertTrue(service.isAllowParallelRuns());
        Assertions.assertTrue(service.getRuntimeSettings().allowParallelRuns());
    }

    @Test
    void acpRuntimeLimitsDefaultAndPersistThroughRuntimeSettings() {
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

        Assertions.assertEquals(4, service.getAcpMaxLiveProcesses());
        Assertions.assertEquals(4, service.getRuntimeSettings().acpMaxLiveProcesses());

        service.updateRuntimeSettings(
                "/tmp/workspace",
                "qwen",
                null,
                900,
                6,
                null,
                null,
                null,
                false,
                "en",
                "qwen --acp",
                "",
                false,
                true,
                "tester"
        );

        Assertions.assertEquals("6", storage.get(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY).getSettingValue());
        Assertions.assertEquals(6, service.getAcpMaxLiveProcesses());
        Assertions.assertEquals(6, service.getRuntimeSettings().acpMaxLiveProcesses());
    }

    @Test
    void workspaceCleanupSettingsDefaultAndPersistThroughRuntimeSettings() {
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

        Assertions.assertEquals(10, service.getRuntimeSettings().diskMinFreeGb());
        Assertions.assertEquals(120, service.getRuntimeSettings().workspaceRetentionDaysTerminal());
        Assertions.assertEquals(10, service.getRuntimeSettings().workspaceRetentionDaysActive());
        Assertions.assertEquals(WorkspaceRetentionSettings.DAILY_CLEANUP_CRON, service.getRuntimeSettings().workspaceCleanupCron());

        service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                25, 7, 14, "0 0 5 * * *", 30, 14, null, null,
                false, "en", "qwen --acp", "", false, null, null, null, "tester"
        ));

        Assertions.assertEquals("25", storage.get(SettingsService.DISK_MIN_FREE_GB_KEY).getSettingValue());
        Assertions.assertEquals("0 0 5 * * *", storage.get(SettingsService.WORKSPACE_CLEANUP_CRON_KEY).getSettingValue());
        Assertions.assertEquals("7", storage.get(SettingsService.WORKSPACE_RETENTION_DAYS_TERMINAL_KEY).getSettingValue());
        Assertions.assertEquals("14", storage.get(SettingsService.WORKSPACE_RETENTION_DAYS_ACTIVE_KEY).getSettingValue());
        Assertions.assertEquals(25, service.getRuntimeSettings().diskMinFreeGb());
        Assertions.assertEquals(7, service.getRuntimeSettings().workspaceRetentionDaysTerminal());
        Assertions.assertEquals(14, service.getRuntimeSettings().workspaceRetentionDaysActive());
        Assertions.assertEquals("30", storage.get(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY).getSettingValue());
        Assertions.assertEquals("14", storage.get(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY).getSettingValue());
        Assertions.assertEquals(30, service.getRuntimeSettings().serverMetricIntervalSeconds());
        Assertions.assertEquals(14, service.getRuntimeSettings().serverMetricRetentionDays());
    }

    @Test
    void partialUpdateKeepsRequiredStringFields() {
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
        service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                "/tmp/workspace", "claude", null, 900, null, null, null, null, null, null,
                null, null, null, "0 0/30 * * * *", null, null, null, null,
                null, null, null, null, null, null, null, null, "tester"
        ));

        Assertions.assertEquals("/tmp/workspace", service.getRuntimeSettings().workspaceRoot());
        Assertions.assertEquals("claude", service.getRuntimeSettings().codingAgent());
        Assertions.assertEquals(900, service.getRuntimeSettings().aiTimeoutSeconds());
        Assertions.assertEquals("0 0/30 * * * *", service.getRuntimeSettings().workspaceCleanupCron());
    }

    @Test
    void workspaceCleanupSettingsNullFieldsKeepCurrentValues() {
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
        service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                25, 7, 14, "0 0 5 * * *", 30, 14, null, null,
                false, "en", "qwen --acp", "", false, null, null, null, "tester"
        ));

        service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                false, "en", "qwen --acp", "", false, null, null, null, "tester"
        ));

        Assertions.assertEquals("25", storage.get(SettingsService.DISK_MIN_FREE_GB_KEY).getSettingValue());
        Assertions.assertEquals("7", storage.get(SettingsService.WORKSPACE_RETENTION_DAYS_TERMINAL_KEY).getSettingValue());
        Assertions.assertEquals("14", storage.get(SettingsService.WORKSPACE_RETENTION_DAYS_ACTIVE_KEY).getSettingValue());
        Assertions.assertEquals("0 0 5 * * *", storage.get(SettingsService.WORKSPACE_CLEANUP_CRON_KEY).getSettingValue());
        Assertions.assertEquals("30", storage.get(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY).getSettingValue());
        Assertions.assertEquals("14", storage.get(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY).getSettingValue());
    }

    @Test
    void workspaceCleanupSettingsRejectOutOfBoundsValues() {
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

        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                        "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                        -1, null, null, null, null, null, null, null,
                        false, "en", "qwen --acp", "", false, null, null, null, "tester"
                ))
        );
        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                        "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                        null, 0, null, null, null, null, null, null,
                        false, "en", "qwen --acp", "", false, null, null, null, "tester"
                ))
        );
        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                        "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                        null, null, 3651, null, null, null, null, null,
                        false, "en", "qwen --acp", "", false, null, null, null, "tester"
                ))
        );
    }

    @Test
    void retentionCronRejectsExpressionWithoutFutureDateButCanReadLegacyValue() {
        var normalizer = new SettingsNormalizer();
        String impossible = "0 0 0 31 2 *";
        Assertions.assertEquals(impossible, normalizer.resolveWorkspaceCleanupCron(impossible));
        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> normalizer.validateWorkspaceCleanupCronForScheduling(impossible));
        Assertions.assertEquals("0 0 3 * * *",
                normalizer.validateWorkspaceCleanupCronForScheduling("0 0 3 * * *"));
    }

    @Test
    void serverMetricSettingsDefaultPersistKeepAndValidate() {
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

        Assertions.assertEquals(30, service.getRuntimeSettings().serverMetricIntervalSeconds());
        Assertions.assertEquals(7, service.getRuntimeSettings().serverMetricRetentionDays());

        service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                null, null, null, null, 10, 14, null, null,
                false, "en", "qwen --acp", "", false, null, null, null, "tester"
        ));

        Assertions.assertEquals("10", storage.get(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY).getSettingValue());
        Assertions.assertEquals("14", storage.get(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY).getSettingValue());
        Assertions.assertEquals(10, service.getRuntimeSettings().serverMetricIntervalSeconds());
        Assertions.assertEquals(14, service.getRuntimeSettings().serverMetricRetentionDays());

        service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                false, "en", "qwen --acp", "", false, null, null, null, "tester"
        ));

        Assertions.assertEquals("10", storage.get(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY).getSettingValue());
        Assertions.assertEquals("14", storage.get(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY).getSettingValue());

        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                        "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                        null, null, null, null, 4, null, null, null,
                        false, "en", "qwen --acp", "", false, null, null, null, "tester"
                ))
        );
        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                        "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                        null, null, null, null, 3601, null, null, null,
                        false, "en", "qwen --acp", "", false, null, null, null, "tester"
                ))
        );
        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(new UpdateRuntimeSettingsCommand(
                        "/tmp/workspace", "qwen", null, 900, null, null, null, null, null, null,
                        null, null, null, null, null, 0, null, null,
                        false, "en", "qwen --acp", "", false, null, null, null, "tester"
                ))
        );
    }

    @Test
    void retentionPoliciesHaveDefaultsAndKeepExplicitValuesOnPartialUpdate() {
        Map<String, SystemSetting> storage = new HashMap<>();
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(storage.get(invocation.getArgument(0))));
        Mockito.when(repository.findAll()).thenAnswer(invocation -> new ArrayList<>(storage.values()));
        Mockito.when(repository.save(Mockito.any(SystemSetting.class))).thenAnswer(invocation -> {
            SystemSetting setting = invocation.getArgument(0);
            storage.put(setting.getSettingKey(), setting);
            return setting;
        });
        SettingsService service = newService(repository);

        Assertions.assertEquals(7, service.getRuntimeSettings().schedulerHistoryRetentionDays());
        Assertions.assertEquals(30, service.getRuntimeSettings().assistantChatRetentionDays());

        service.updateRuntimeSettings(retentionCommand(30, 0));
        service.updateRuntimeSettings(retentionCommand(null, null));

        Assertions.assertEquals("30", storage.get(SettingsService.SCHEDULER_HISTORY_RETENTION_DAYS_KEY).getSettingValue());
        Assertions.assertEquals("0", storage.get(SettingsService.ASSISTANT_CHAT_RETENTION_DAYS_KEY).getSettingValue());
        Assertions.assertEquals(30, service.getRuntimeSettings().schedulerHistoryRetentionDays());
        Assertions.assertEquals(0, service.getRuntimeSettings().assistantChatRetentionDays());

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(retentionCommand(0, null)));
        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(retentionCommand(-1, null)));
        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(retentionCommand(null, -1)));
    }

    private UpdateRuntimeSettingsCommand retentionCommand(Integer historyDays, Integer chatDays) {
        return new UpdateRuntimeSettingsCommand(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, historyDays, chatDays,
                null, null, null, null, null, null, null, null, "test");
    }

    @Test
    void retiredAcpIdleSettingsDoNotAffectRuntimeReads() {
        Map<String, SystemSetting> storage = new HashMap<>();
        storage.put("runtime.acp_gate_idle_timeout_seconds", SystemSetting.builder()
                .settingKey("runtime.acp_gate_idle_timeout_seconds")
                .settingValue("10")
                .build());
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString()))
                .thenAnswer((invocation) -> Optional.ofNullable(storage.get(invocation.getArgument(0))));
        Mockito.when(repository.findAll())
                .thenAnswer((invocation) -> new ArrayList<>(storage.values()));

        SettingsService service = newService(repository);

        Assertions.assertEquals(4, service.getRuntimeSettings().acpMaxLiveProcesses());
    }

    @Test
    void aiTimeoutAllowsFourHoursButRejectsAnythingHigher() {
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
                null,
                14400,
                false,
                "en",
                "qwen --acp",
                "",
                false,
                true,
                "tester"
        );

        Assertions.assertEquals(14400, service.getAiTimeoutSeconds());
        Assertions.assertEquals("14400", storage.get(SettingsService.AI_TIMEOUT_SECONDS_KEY).getSettingValue());

        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.updateRuntimeSettings(
                        "/tmp/workspace",
                        "qwen",
                        null,
                        14401,
                        false,
                        "en",
                        "qwen --acp",
                        "",
                        false,
                        true,
                        "tester"
                )
        );
    }

    @Test
    void agentLoginShellFlagDefaultsToTrueAndCanBeDisabled() {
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
        Assertions.assertTrue(service.isAgentLoginShellEnabled());
        Assertions.assertTrue(service.getRuntimeSettings().agentLoginShellEnabled());

        service.updateRuntimeSettings(
                "/tmp/workspace",
                "qwen",
                null,
                900,
                false,
                "en",
                "qwen --acp",
                "",
                false,
                false,
                "tester"
        );

        Assertions.assertEquals("false", storage.get(SettingsService.AGENT_LOGIN_SHELL_ENABLED_KEY).getSettingValue());
        Assertions.assertFalse(service.isAgentLoginShellEnabled());
        Assertions.assertFalse(service.getRuntimeSettings().agentLoginShellEnabled());
    }

    @Test
    void updateCatalogSettingsKeepsExistingNonScmValuesWhenFieldsAreMissing() {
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
        service.updateCatalogSettings(
                "https://example.com/catalog.git",
                "main",
                true,
                "branch",
                "private-key",
                "public-key",
                "passphrase",
                "certificate",
                "certificate-key",
                null,
                "local-user",
                "local-user@example.com",
                "tester"
        );

        service.updateCatalogSettings(
                null, null, null, null, null, null, null, null, null,
                null, null, null, "tester2"
        );

        Assertions.assertEquals("https://example.com/catalog.git", storage.get(SettingsService.CATALOG_REPO_URL_KEY).getSettingValue());
        Assertions.assertEquals("main", storage.get(SettingsService.CATALOG_DEFAULT_BRANCH_KEY).getSettingValue());
        Assertions.assertEquals("branch", storage.get(SettingsService.CATALOG_PUBLISH_MODE_KEY).getSettingValue());
        Assertions.assertEquals("private-key", storage.get(SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY).getSettingValue());
        Assertions.assertFalse(storage.containsKey("catalog.scm.provider"));
        Assertions.assertFalse(storage.containsKey("catalog.scm.api_base_url"));
        Assertions.assertFalse(storage.containsKey("catalog.scm.api_token"));
        Assertions.assertEquals("local-user", storage.get("git.local_identity.name").getSettingValue());
        Assertions.assertEquals("local-user@example.com", storage.get("git.local_identity.email").getSettingValue());
        Assertions.assertFalse(storage.containsKey("catalog.local_git.username"));
        Assertions.assertFalse(storage.containsKey("catalog.local_git.email"));
    }

    @Test
    void updateRuntimeSettingsDoesNotChangeCatalogSettings() {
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
        service.updateCatalogSettings(
                "https://example.com/catalog.git",
                "release",
                false,
                "pr",
                "",
                "",
                "",
                "",
                "",
                null,
                "local-user",
                "local-user@example.com",
                "tester"
        );

        service.updateRuntimeSettings(
                "/tmp/workspace",
                "claude",
                null,
                1200,
                true,
                "ru",
                "npx -y @agentclientprotocol/claude-agent-acp",
                "{\"agent\":\"claude\"}",
                true,
                "tester2"
        );

        SettingsService.RuntimeSettings settings = service.getRuntimeSettings();
        Assertions.assertEquals("https://example.com/catalog.git", settings.catalogRepoUrl());
        Assertions.assertEquals("release", settings.catalogDefaultBranch());
        Assertions.assertFalse(settings.catalogVerifyChecksum());
        Assertions.assertEquals("pr", settings.publishMode());
        Assertions.assertEquals("local-user", settings.localGitUsername());
        Assertions.assertEquals("local-user@example.com", settings.localGitEmail());
    }
}
