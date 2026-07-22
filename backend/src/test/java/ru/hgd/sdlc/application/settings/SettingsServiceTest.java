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
        Assertions.assertEquals(
                "opencode acp",
                service.getRuntimeAgentLaunchCommand("opencode")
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

        Assertions.assertEquals(1800, service.getAcpIdleTimeoutSeconds());
        Assertions.assertEquals(180, service.getAcpGateIdleTimeoutSeconds());
        Assertions.assertEquals(4, service.getAcpMaxLiveProcesses());
        Assertions.assertEquals(1800, service.getRuntimeSettings().acpIdleTimeoutSeconds());
        Assertions.assertEquals(180, service.getRuntimeSettings().acpGateIdleTimeoutSeconds());
        Assertions.assertEquals(4, service.getRuntimeSettings().acpMaxLiveProcesses());

        service.updateRuntimeSettings(
                "/tmp/workspace",
                "qwen",
                900,
                120,
                60,
                2,
                false,
                "en",
                "qwen --acp",
                "",
                false,
                true,
                "tester"
        );

        Assertions.assertEquals("120", storage.get(SettingsService.ACP_IDLE_TIMEOUT_SECONDS_KEY).getSettingValue());
        Assertions.assertEquals("60", storage.get(SettingsService.ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY).getSettingValue());
        Assertions.assertEquals("2", storage.get(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY).getSettingValue());
        Assertions.assertEquals(120, service.getAcpIdleTimeoutSeconds());
        Assertions.assertEquals(60, service.getAcpGateIdleTimeoutSeconds());
        Assertions.assertEquals(2, service.getAcpMaxLiveProcesses());
        Assertions.assertEquals(120, service.getRuntimeSettings().acpIdleTimeoutSeconds());
        Assertions.assertEquals(60, service.getRuntimeSettings().acpGateIdleTimeoutSeconds());
        Assertions.assertEquals(2, service.getRuntimeSettings().acpMaxLiveProcesses());
    }

    @Test
    void acpGateIdleTimeoutReadPathsUseNormalizerValidation() {
        Map<String, SystemSetting> storage = new HashMap<>();
        storage.put(SettingsService.ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY, SystemSetting.builder()
                .settingKey(SettingsService.ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY)
                .settingValue("10")
                .build());
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString()))
                .thenAnswer((invocation) -> Optional.ofNullable(storage.get(invocation.getArgument(0))));
        Mockito.when(repository.findAll())
                .thenAnswer((invocation) -> new ArrayList<>(storage.values()));

        SettingsService service = newService(repository);

        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                service::getAcpGateIdleTimeoutSeconds
        );
        Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                service::getRuntimeSettings
        );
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
    void updateCatalogSettingsKeepsExistingValuesWhenFieldsAreMissing() {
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
                "git-bot",
                null,
                "gitea",
                "https://gitea.example.com/api/v1",
                "token-1",
                "local-user",
                "local-user@example.com",
                "tester"
        );

        service.updateCatalogSettings(
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, "token-2", null, null, "tester2"
        );

        Assertions.assertEquals("https://example.com/catalog.git", storage.get(SettingsService.CATALOG_REPO_URL_KEY).getSettingValue());
        Assertions.assertEquals("main", storage.get(SettingsService.CATALOG_DEFAULT_BRANCH_KEY).getSettingValue());
        Assertions.assertEquals("branch", storage.get(SettingsService.CATALOG_PUBLISH_MODE_KEY).getSettingValue());
        Assertions.assertEquals("private-key", storage.get(SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY).getSettingValue());
        Assertions.assertEquals("gitea", storage.get(SettingsService.CATALOG_SCM_PROVIDER_KEY).getSettingValue());
        Assertions.assertEquals("https://gitea.example.com/api/v1", storage.get(SettingsService.CATALOG_SCM_API_BASE_URL_KEY).getSettingValue());
        Assertions.assertEquals("token-2", storage.get(SettingsService.CATALOG_SCM_API_TOKEN_KEY).getSettingValue());
        Assertions.assertEquals("local-user", storage.get(SettingsService.CATALOG_LOCAL_GIT_USERNAME_KEY).getSettingValue());
        Assertions.assertEquals("local-user@example.com", storage.get(SettingsService.CATALOG_LOCAL_GIT_EMAIL_KEY).getSettingValue());
    }

    @Test
    void updateCatalogSettingsAcceptsBitbucketProvider() {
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
                "git-bot",
                null,
                "bitbucket",
                "",
                "token-1",
                "local-user",
                "local-user@example.com",
                "tester"
        );

        Assertions.assertEquals("bitbucket", storage.get(SettingsService.CATALOG_SCM_PROVIDER_KEY).getSettingValue());
        Assertions.assertEquals("", storage.get(SettingsService.CATALOG_SCM_API_BASE_URL_KEY).getSettingValue());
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
                "git-bot",
                null,
                "github",
                "https://api.github.com",
                "token-1",
                "local-user",
                "local-user@example.com",
                "tester"
        );

        service.updateRuntimeSettings(
                "/tmp/workspace",
                "claude",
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
        Assertions.assertEquals("git-bot", settings.gitUsername());
        Assertions.assertEquals("github", settings.scmProvider());
        Assertions.assertEquals("https://api.github.com", settings.scmApiBaseUrl());
        Assertions.assertEquals("token-1", settings.scmApiToken());
        Assertions.assertEquals("local-user", settings.localGitUsername());
        Assertions.assertEquals("local-user@example.com", settings.localGitEmail());
    }
}
