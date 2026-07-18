package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Component
public class RuntimeSettingsAssembler {

    private final SystemSettingStore systemSettingStore;
    private final SettingsNormalizer normalizer;
    private final AgentTemplateLoader agentTemplateLoader;
    private final ScmProviderConfigService scmProviderConfigService;

    @Autowired
    public RuntimeSettingsAssembler(
            SystemSettingStore systemSettingStore,
            SettingsNormalizer normalizer,
            AgentTemplateLoader agentTemplateLoader,
            ScmProviderConfigService scmProviderConfigService
    ) {
        this.systemSettingStore = systemSettingStore;
        this.normalizer = normalizer;
        this.agentTemplateLoader = agentTemplateLoader;
        this.scmProviderConfigService = scmProviderConfigService;
    }

    public RuntimeSettingsAssembler(
            SystemSettingStore systemSettingStore,
            SettingsNormalizer normalizer,
            AgentTemplateLoader agentTemplateLoader
    ) {
        this(systemSettingStore, normalizer, agentTemplateLoader, null);
    }

    @Transactional(readOnly = true)
    public SettingsService.RuntimeSettings getRuntimeSettings() {
        Map<String, SystemSetting> all = systemSettingStore.loadAll();

        String rawAgent = str(all, SettingsService.CODING_AGENT_KEY, null);
        String codingAgent = (rawAgent == null || rawAgent.isBlank())
                ? "qwen"
                : normalizer.normalizeCodingAgent(rawAgent);

        String launchKey = agentTemplateLoader.agentLaunchCommandKey(codingAgent);
        String settingsJsonKey = agentTemplateLoader.agentSettingsJsonKey(codingAgent);
        String settingsJsonEnabledKey = agentTemplateLoader.agentSettingsJsonEnabledKey(codingAgent);

        String launchRaw = str(all, launchKey, null);
        String launchCommand = (launchRaw != null && !launchRaw.isBlank())
                ? launchRaw
                : agentTemplateLoader.defaultAgentLaunchCommand(codingAgent);

        String scmProvider = normalizer.normalizeScmProvider(str(all, SettingsService.CATALOG_SCM_PROVIDER_KEY, null));
        String scmApiBaseUrl = normalizer.normalizeScmApiBaseUrl(
                scmProvider, str(all, SettingsService.CATALOG_SCM_API_BASE_URL_KEY, null));

        SystemSetting latest = systemSettingStore.latestOf(all.values());

        return new SettingsService.RuntimeSettings(
                strOr(all, SettingsService.WORKSPACE_ROOT_KEY, "/tmp/workspace"),
                codingAgent,
                intOr(all, SettingsService.AI_TIMEOUT_SECONDS_KEY, 900),
                intOr(all, SettingsService.ACP_IDLE_TIMEOUT_SECONDS_KEY, 1800),
                intOr(all, SettingsService.ACP_MAX_LIVE_PROCESSES_KEY, 4),
                boolOr(all, SettingsService.ALLOW_PARALLEL_RUNS_KEY, false),
                promptLanguage(all),
                launchCommand,
                strOr(all, settingsJsonKey, ""),
                agentTemplateLoader.loadTemplate(codingAgent),
                boolOr(all, settingsJsonEnabledKey, false),
                boolOr(all, SettingsService.AGENT_LOGIN_SHELL_ENABLED_KEY, true),
                strOr(all, SettingsService.CATALOG_REPO_URL_KEY, ""),
                strOr(all, SettingsService.CATALOG_DEFAULT_BRANCH_KEY, ""),
                boolOr(all, SettingsService.CATALOG_VERIFY_CHECKSUM_KEY, true),
                normalizer.normalizePublishMode(str(all, SettingsService.CATALOG_PUBLISH_MODE_KEY, null)),
                strOr(all, SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY, ""),
                strOr(all, SettingsService.CATALOG_GIT_SSH_PUBLIC_KEY, ""),
                strOr(all, SettingsService.CATALOG_GIT_SSH_PASSPHRASE, ""),
                strOr(all, SettingsService.CATALOG_GIT_CERTIFICATE, ""),
                strOr(all, SettingsService.CATALOG_GIT_CERTIFICATE_KEY, ""),
                strOr(all, SettingsService.CATALOG_GIT_USERNAME_KEY, ""),
                "",
                uuidOrNull(str(all, SettingsService.CATALOG_SCM_PROVIDER_ID_KEY, null)),
                scmProvider,
                scmApiBaseUrl,
                normalizer.trimToEmpty(str(all, SettingsService.CATALOG_SCM_API_TOKEN_KEY, "")),
                normalizer.normalizeLocalGitUsername(str(all, SettingsService.CATALOG_LOCAL_GIT_USERNAME_KEY, null)),
                normalizer.normalizeLocalGitEmail(str(all, SettingsService.CATALOG_LOCAL_GIT_EMAIL_KEY, null)),
                latest == null ? null : latest.getUpdatedAt(),
                latest == null ? null : latest.getUpdatedBy()
        );
    }

    @Transactional(readOnly = true)
    public SettingsService.AgentCommandResult getRuntimeAgentCommand(String codingAgent) {
        if (codingAgent == null || codingAgent.isBlank()) {
            throw new ValidationException("coding_agent is required");
        }
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return new SettingsService.AgentCommandResult(
                normalizedAgent,
                systemSettingStore.getRuntimeAgentLaunchCommand(normalizedAgent),
                systemSettingStore.getRuntimeAgentSettingsJson(normalizedAgent),
                systemSettingStore.getRuntimeAgentSettingsJsonTemplate(normalizedAgent),
                systemSettingStore.isRuntimeAgentSettingsJsonEnabled(normalizedAgent)
        );
    }

    @Transactional(readOnly = true)
    public List<SettingsService.PublishModeOption> listAvailablePublishModes(String contextRaw) {
        String context = contextRaw == null ? "" : contextRaw.trim().toLowerCase(Locale.ROOT);
        boolean debugContext = "debug".equals(context);
        boolean prAvailable = isPrPublishModeAvailable();
        List<SettingsService.PublishModeOption> options = new ArrayList<>();
        if (debugContext) {
            options.add(option(RunPublishMode.LOCAL, true));
        } else {
            options.add(option(RunPublishMode.BRANCH, true));
            options.add(option(RunPublishMode.DIRECT_PUSH, true));
            options.add(option(RunPublishMode.PR, prAvailable));
        }
        return List.copyOf(options);
    }

    @Transactional
    public SettingsService.RuntimeSettings updateRuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            int aiTimeoutSeconds,
            Integer acpIdleTimeoutSeconds,
            Integer acpMaxLiveProcesses,
            Boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentSettingsJson,
            Boolean agentSettingsJsonEnabled,
            Boolean agentLoginShellEnabled,
            String actorId
    ) {
        SystemSetting workspaceSetting = systemSettingStore.updateWorkspaceRoot(workspaceRoot, actorId);
        SystemSetting codingAgentSetting = systemSettingStore.updateRuntimeCodingAgent(codingAgent, actorId);
        SystemSetting aiTimeoutSetting = systemSettingStore.updateAiTimeoutSeconds(aiTimeoutSeconds, actorId);
        int normalizedAcpIdleTimeoutSeconds = acpIdleTimeoutSeconds != null
                ? acpIdleTimeoutSeconds
                : systemSettingStore.getAcpIdleTimeoutSeconds();
        SystemSetting acpIdleTimeoutSetting = systemSettingStore.updateAcpIdleTimeoutSeconds(
                normalizedAcpIdleTimeoutSeconds, actorId);
        int normalizedAcpMaxLiveProcesses = acpMaxLiveProcesses != null
                ? acpMaxLiveProcesses
                : systemSettingStore.getAcpMaxLiveProcesses();
        SystemSetting acpMaxLiveProcessesSetting = systemSettingStore.updateAcpMaxLiveProcesses(
                normalizedAcpMaxLiveProcesses, actorId);
        boolean normalizedAllowParallelRuns = allowParallelRuns != null
                ? allowParallelRuns
                : systemSettingStore.isAllowParallelRuns();
        SystemSetting allowParallelRunsSetting = systemSettingStore.updateAllowParallelRuns(normalizedAllowParallelRuns, actorId);
        SystemSetting promptLanguageSetting = systemSettingStore.updatePromptLanguage(promptLanguage, actorId);

        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgentSetting.getSettingValue());
        SystemSetting launchCommandSetting = systemSettingStore.updateRuntimeAgentLaunchCommand(
                normalizedAgent, agentLaunchCommand, actorId);

        String normalizedAgentSettingsJson = agentSettingsJson != null
                ? normalizer.normalizeAgentSettingsJson(agentSettingsJson)
                : systemSettingStore.getRuntimeAgentSettingsJson(normalizedAgent);
        SystemSetting settingsJsonSetting = systemSettingStore.updateRuntimeAgentSettingsJson(
                normalizedAgent, normalizedAgentSettingsJson, actorId);

        boolean normalizedAgentSettingsJsonEnabled = agentSettingsJsonEnabled != null
                ? agentSettingsJsonEnabled
                : systemSettingStore.isRuntimeAgentSettingsJsonEnabled(normalizedAgent);
        SystemSetting settingsJsonEnabledSetting = systemSettingStore.updateRuntimeAgentSettingsJsonEnabled(
                normalizedAgent, normalizedAgentSettingsJsonEnabled, actorId);
        boolean normalizedAgentLoginShellEnabled = agentLoginShellEnabled != null
                ? agentLoginShellEnabled
                : systemSettingStore.isAgentLoginShellEnabled();
        SystemSetting loginShellEnabledSetting = systemSettingStore.updateAgentLoginShellEnabled(
                normalizedAgentLoginShellEnabled, actorId);

        systemSettingStore.latestOf(
                workspaceSetting, codingAgentSetting, aiTimeoutSetting,
                acpIdleTimeoutSetting, acpMaxLiveProcessesSetting,
                allowParallelRunsSetting, promptLanguageSetting, launchCommandSetting,
                settingsJsonSetting, settingsJsonEnabledSetting,
                loginShellEnabledSetting
        );

        return getRuntimeSettings();
    }

    @Transactional
    public SettingsService.RuntimeSettings updateCatalogSettings(
            String catalogRepoUrl,
            String catalogDefaultBranch,
            Boolean catalogVerifyChecksum,
            String publishMode,
            String gitSshPrivateKey,
            String gitSshPublicKey,
            String gitSshPassphrase,
            String gitCertificate,
            String gitCertificateKey,
            String gitUsername,
            String gitPasswordOrPat,
            UUID catalogScmProviderId,
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
            String localGitUsername,
            String localGitEmail,
            String actorId
    ) {
        String resolvedCatalogRepoUrl = catalogRepoUrl == null
                ? currentSettingValue(SettingsService.CATALOG_REPO_URL_KEY)
                : catalogRepoUrl.trim();
        String resolvedCatalogDefaultBranch = catalogDefaultBranch == null
                ? currentSettingValue(SettingsService.CATALOG_DEFAULT_BRANCH_KEY)
                : normalizer.normalizeBranch(catalogDefaultBranch);
        String resolvedPublishMode = publishMode == null
                ? systemSettingStore.getCatalogPublishMode()
                : normalizer.normalizePublishMode(publishMode);
        String resolvedGitSshPrivateKey = gitSshPrivateKey == null
                ? currentSettingValue(SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY)
                : gitSshPrivateKey;
        String resolvedGitSshPublicKey = gitSshPublicKey == null
                ? currentSettingValue(SettingsService.CATALOG_GIT_SSH_PUBLIC_KEY)
                : gitSshPublicKey;
        String resolvedGitSshPassphrase = gitSshPassphrase == null
                ? currentSettingValue(SettingsService.CATALOG_GIT_SSH_PASSPHRASE)
                : gitSshPassphrase;
        String resolvedGitCertificate = gitCertificate == null
                ? currentSettingValue(SettingsService.CATALOG_GIT_CERTIFICATE)
                : gitCertificate;
        String resolvedGitCertificateKey = gitCertificateKey == null
                ? currentSettingValue(SettingsService.CATALOG_GIT_CERTIFICATE_KEY)
                : gitCertificateKey;
        String resolvedGitUsername = gitUsername == null
                ? currentSettingValue(SettingsService.CATALOG_GIT_USERNAME_KEY)
                : gitUsername.trim();
        UUID resolvedCatalogScmProviderId = catalogScmProviderId == null
                ? uuidOrNull(currentSettingValue(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY))
                : catalogScmProviderId;
        if (resolvedCatalogScmProviderId != null && scmProviderConfigService != null) {
            scmProviderConfigService.getRequired(resolvedCatalogScmProviderId);
        }

        String resolvedScmProvider = scmProvider == null
                ? systemSettingStore.getCatalogScmProvider()
                : normalizer.normalizeScmProvider(scmProvider);
        String resolvedScmApiBaseUrl = scmApiBaseUrl == null
                ? systemSettingStore.getCatalogScmApiBaseUrl()
                : normalizer.normalizeScmApiBaseUrl(resolvedScmProvider, scmApiBaseUrl);
        String resolvedScmTokenSource = scmApiToken != null
                ? scmApiToken
                : gitPasswordOrPat;
        String resolvedScmApiToken = resolvedScmTokenSource == null
                ? systemSettingStore.getCatalogScmApiToken()
                : normalizer.trimToEmpty(resolvedScmTokenSource);
        String resolvedLocalGitUsername = localGitUsername == null
                ? systemSettingStore.getCatalogLocalGitUsername()
                : normalizer.normalizeLocalGitUsername(localGitUsername);
        String resolvedLocalGitEmail = localGitEmail == null
                ? systemSettingStore.getCatalogLocalGitEmail()
                : normalizer.normalizeLocalGitEmail(localGitEmail);

        systemSettingStore.upsert(SettingsService.CATALOG_REPO_URL_KEY,
                resolvedCatalogRepoUrl, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_DEFAULT_BRANCH_KEY,
                resolvedCatalogDefaultBranch, actorId);
        boolean resolvedVerifyChecksum = catalogVerifyChecksum != null
                ? catalogVerifyChecksum
                : systemSettingStore.isCatalogVerifyChecksum();
        systemSettingStore.upsert(SettingsService.CATALOG_VERIFY_CHECKSUM_KEY,
                Boolean.toString(resolvedVerifyChecksum), actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_PUBLISH_MODE_KEY,
                resolvedPublishMode, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY,
                resolvedGitSshPrivateKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PUBLIC_KEY,
                resolvedGitSshPublicKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PASSPHRASE,
                resolvedGitSshPassphrase, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_CERTIFICATE,
                resolvedGitCertificate, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_CERTIFICATE_KEY,
                resolvedGitCertificateKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_USERNAME_KEY,
                resolvedGitUsername, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_PASSWORD_KEY, "", actorId);
        systemSettingStore.upsert(
                SettingsService.CATALOG_SCM_PROVIDER_ID_KEY,
                resolvedCatalogScmProviderId == null ? "" : resolvedCatalogScmProviderId.toString(),
                actorId
        );
        systemSettingStore.upsert(SettingsService.CATALOG_SCM_PROVIDER_KEY, resolvedScmProvider, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_SCM_API_BASE_URL_KEY,
                resolvedScmApiBaseUrl, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_SCM_API_TOKEN_KEY, resolvedScmApiToken, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_LOCAL_GIT_USERNAME_KEY,
                resolvedLocalGitUsername, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_LOCAL_GIT_EMAIL_KEY,
                resolvedLocalGitEmail, actorId);

        return getRuntimeSettings();
    }

    private boolean isPrPublishModeAvailable() {
        // Prefer credentials from linked catalog SCM provider or any configured SCM provider.
        // Legacy catalog.scm.api_* keys remain as a fallback for older installs.
        if (scmProviderConfigService != null) {
            UUID catalogProviderId = parseUuidOrNull(
                    systemSettingStore.findSetting(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY)
                            .map(SystemSetting::getSettingValue)
                            .orElse(null)
            );
            if (catalogProviderId != null) {
                try {
                    if (hasPrCredentials(scmProviderConfigService.getRequired(catalogProviderId))) {
                        return true;
                    }
                } catch (NotFoundException ignored) {
                    // Fall through to other checks.
                }
            }
            if (scmProviderConfigService.list().stream().anyMatch(provider ->
                    !normalizer.trimToEmpty(provider.apiBaseUrl()).isBlank() && provider.tokenMasked())) {
                return true;
            }
        }

        String apiBaseUrl = normalizer.trimToEmpty(
                systemSettingStore.findSetting(SettingsService.CATALOG_SCM_API_BASE_URL_KEY)
                        .map(SystemSetting::getSettingValue).orElse(""));
        String apiToken = normalizer.trimToEmpty(
                systemSettingStore.findSetting(SettingsService.CATALOG_SCM_API_TOKEN_KEY)
                        .map(SystemSetting::getSettingValue).orElse(""));
        return !apiBaseUrl.isBlank() && !apiToken.isBlank();
    }

    private boolean hasPrCredentials(ScmProviderConfig provider) {
        if (provider == null) {
            return false;
        }
        return !normalizer.trimToEmpty(provider.getApiBaseUrl()).isBlank()
                && !normalizer.trimToEmpty(provider.getApiToken()).isBlank();
    }

    private UUID parseUuidOrNull(String value) {
        String normalized = normalizer.trimToEmpty(value);
        if (normalized.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(normalized);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private SettingsService.PublishModeOption option(RunPublishMode mode, boolean enabled) {
        return new SettingsService.PublishModeOption(mode.apiValue(), mode.label(), enabled);
    }

    private UUID uuidOrNull(String value) {
        String normalized = normalizer.trimToEmpty(value);
        if (normalized.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(normalized);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid catalog_scm_provider_id: " + normalized);
        }
    }

    // ── Map extraction helpers ────────────────────────────────────────────────

    private String str(Map<String, SystemSetting> m, String key, String def) {
        SystemSetting s = m.get(key);
        return (s == null || s.getSettingValue() == null) ? def : s.getSettingValue();
    }

    private String currentSettingValue(String key) {
        return systemSettingStore.findSetting(key)
                .map(SystemSetting::getSettingValue)
                .orElse("");
    }

    private String strOr(Map<String, SystemSetting> m, String key, String def) {
        SystemSetting s = m.get(key);
        if (s == null || s.getSettingValue() == null || s.getSettingValue().isBlank()) return def;
        return s.getSettingValue();
    }

    private boolean boolOr(Map<String, SystemSetting> m, String key, boolean def) {
        SystemSetting s = m.get(key);
        if (s == null || s.getSettingValue() == null || s.getSettingValue().isBlank()) return def;
        return Boolean.parseBoolean(s.getSettingValue().trim());
    }

    private int intOr(Map<String, SystemSetting> m, String key, int def) {
        SystemSetting s = m.get(key);
        if (s == null || s.getSettingValue() == null || s.getSettingValue().isBlank()) return def;
        try {
            return Integer.parseInt(s.getSettingValue().trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private String promptLanguage(Map<String, SystemSetting> m) {
        String raw = str(m, SettingsService.PROMPT_LANGUAGE_KEY, null);
        return (raw == null || raw.isBlank()) ? "en" : normalizer.normalizePromptLanguage(raw);
    }
}
