package ru.hgd.sdlc.application.settings;

import java.util.ArrayList;
import java.util.HashMap;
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
    void defaultAgentLaunchCommandsIncludeModelPlaceholder() {
        SettingsRepository repository = Mockito.mock(SettingsRepository.class);
        Mockito.when(repository.findById(Mockito.anyString())).thenReturn(Optional.empty());

        SettingsService service = newService(repository);

        Assertions.assertEquals(
                "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                service.getRuntimeAgentLaunchCommand("qwen")
        );
        Assertions.assertEquals(
                "claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
                service.getRuntimeAgentLaunchCommand("claude")
        );
        Assertions.assertEquals(
                "CODEX_MODEL={{MODEL}} codex exec --yolo --json {{PROMPT}}",
                service.getRuntimeAgentLaunchCommand("codex")
        );
        Assertions.assertEquals(
                "gigacode --model {{MODEL}} -p {{PROMPT}} --approval-mode auto-edit --output-format stream-json --include-partial-messages",
                service.getRuntimeAgentLaunchCommand("gigacode")
        );
    }

    @Test
    void rulesPolicyIsPersistedAndReturnedInRuntimeSettings() {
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
                "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen init",
                "project_only",
                "",
                false,
                "tester"
        );

        String key = SettingsService.AGENT_RULES_POLICY_KEY_PREFIX + "qwen";
        Assertions.assertEquals("project_only", storage.get(key).getSettingValue());
        Assertions.assertEquals("project_only", service.getRuntimeAgentRulesPolicy("qwen"));
        Assertions.assertEquals("project_only", service.getRuntimeSettings().rulesPolicy());
    }

    @Test
    void rulesPolicyDefaultsToSmartWhenMissing() {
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
                "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen init",
                null,
                "",
                false,
                "tester"
        );

        Assertions.assertEquals("smart", service.getRuntimeAgentRulesPolicy("qwen"));
        Assertions.assertEquals("smart", service.getRuntimeSettings().rulesPolicy());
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
                "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen init",
                "flow_only",
                "",
                false,
                "tester"
        );

        Assertions.assertEquals("true", storage.get(SettingsService.ALLOW_PARALLEL_RUNS_KEY).getSettingValue());
        Assertions.assertTrue(service.isAllowParallelRuns());
        Assertions.assertTrue(service.getRuntimeSettings().allowParallelRuns());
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
                "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen init",
                "smart",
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
                        "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                        "qwen init",
                        "smart",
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
                "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
                "qwen -p \"/init\" --approval-mode yolo",
                "smart",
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
                "claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json -p {{PROMPT}}",
                "claude -p \"/init\" --permission-mode acceptEdits",
                "flow_only",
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
