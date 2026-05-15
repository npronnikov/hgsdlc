package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class RuntimeSettingsAssembler {

    private final SystemSettingStore systemSettingStore;
    private final SettingsNormalizer normalizer;
    private final AgentTemplateLoader agentTemplateLoader;

    public RuntimeSettingsAssembler(
            SystemSettingStore systemSettingStore,
            SettingsNormalizer normalizer,
            AgentTemplateLoader agentTemplateLoader
    ) {
        this.systemSettingStore = systemSettingStore;
        this.normalizer = normalizer;
        this.agentTemplateLoader = agentTemplateLoader;
    }

    @Transactional(readOnly = true)
    public SettingsService.RuntimeSettings getRuntimeSettings() {
        Map<String, SystemSetting> all = systemSettingStore.loadAll();

        String rawAgent = str(all, SettingsService.CODING_AGENT_KEY, null);
        String codingAgent = (rawAgent == null || rawAgent.isBlank())
                ? "qwen"
                : normalizer.normalizeCodingAgent(rawAgent);

        String launchKey = agentTemplateLoader.agentLaunchCommandKey(codingAgent);
        String initKey = agentTemplateLoader.agentInitCommandKey(codingAgent);
        String autoInitKey = agentTemplateLoader.agentAutoInitWhenNoRuleKey(codingAgent);
        String settingsJsonKey = agentTemplateLoader.agentSettingsJsonKey(codingAgent);
        String settingsJsonEnabledKey = agentTemplateLoader.agentSettingsJsonEnabledKey(codingAgent);

        String launchRaw = str(all, launchKey, null);
        String launchCommand = (launchRaw != null && !launchRaw.isBlank())
                ? launchRaw
                : agentTemplateLoader.defaultAgentLaunchCommand(codingAgent);

        String initRaw = str(all, initKey, null);
        String initCommand = (initRaw != null && !initRaw.isBlank())
                ? initRaw
                : agentTemplateLoader.defaultAgentInitCommand(codingAgent);

        String scmProvider = normalizer.normalizeScmProvider(str(all, SettingsService.CATALOG_SCM_PROVIDER_KEY, null));
        String scmApiBaseUrl = normalizer.normalizeScmApiBaseUrl(
                scmProvider, str(all, SettingsService.CATALOG_SCM_API_BASE_URL_KEY, null));

        SystemSetting latest = systemSettingStore.latestOf(all.values());

        return new SettingsService.RuntimeSettings(
                strOr(all, SettingsService.WORKSPACE_ROOT_KEY, "/tmp/workspace"),
                codingAgent,
                intOr(all, SettingsService.AI_TIMEOUT_SECONDS_KEY, 900),
                boolOr(all, SettingsService.ALLOW_PARALLEL_RUNS_KEY, false),
                promptLanguage(all),
                launchCommand,
                initCommand,
                boolOr(all, autoInitKey, false),
                strOr(all, settingsJsonKey, ""),
                agentTemplateLoader.loadTemplate(codingAgent),
                boolOr(all, settingsJsonEnabledKey, false),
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
                systemSettingStore.getRuntimeAgentInitCommand(normalizedAgent),
                systemSettingStore.isRuntimeAgentAutoInitWhenNoRule(normalizedAgent),
                systemSettingStore.getRuntimeAgentSettingsJson(normalizedAgent),
                systemSettingStore.getRuntimeAgentSettingsJsonTemplate(normalizedAgent),
                systemSettingStore.isRuntimeAgentSettingsJsonEnabled(normalizedAgent)
        );
    }

    @Transactional(readOnly = true)
    public List<SettingsService.PublishModeOption> listAvailablePublishModes(String contextRaw) {
        String context = contextRaw == null ? "" : contextRaw.trim().toLowerCase(Locale.ROOT);
        boolean includeLocal = "debug".equals(context);
        boolean prAvailable = isPrPublishModeAvailable();
        List<SettingsService.PublishModeOption> options = new ArrayList<>();
        if (includeLocal) {
            options.add(new SettingsService.PublishModeOption("local", "Local (commit only)"));
        }
        options.add(new SettingsService.PublishModeOption("branch", includeLocal ? "Branch (push branch)" : "Branch"));
        if (prAvailable) {
            options.add(new SettingsService.PublishModeOption("pr", includeLocal ? "PR (push + create PR)" : "Pull Request"));
        }
        return List.copyOf(options);
    }

    @Transactional
    public SettingsService.RuntimeSettings updateRuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            int aiTimeoutSeconds,
            Boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentInitCommand,
            Boolean autoInitWhenNoRule,
            String agentSettingsJson,
            Boolean agentSettingsJsonEnabled,
            String actorId
    ) {
        SystemSetting workspaceSetting = systemSettingStore.updateWorkspaceRoot(workspaceRoot, actorId);
        SystemSetting codingAgentSetting = systemSettingStore.updateRuntimeCodingAgent(codingAgent, actorId);
        SystemSetting aiTimeoutSetting = systemSettingStore.updateAiTimeoutSeconds(aiTimeoutSeconds, actorId);
        boolean normalizedAllowParallelRuns = allowParallelRuns != null
                ? allowParallelRuns
                : systemSettingStore.isAllowParallelRuns();
        SystemSetting allowParallelRunsSetting = systemSettingStore.updateAllowParallelRuns(normalizedAllowParallelRuns, actorId);
        SystemSetting promptLanguageSetting = systemSettingStore.updatePromptLanguage(promptLanguage, actorId);

        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgentSetting.getSettingValue());
        SystemSetting launchCommandSetting = systemSettingStore.updateRuntimeAgentLaunchCommand(
                normalizedAgent, agentLaunchCommand, actorId);
        String normalizedInitCommand = (agentInitCommand != null && !agentInitCommand.isBlank())
                ? agentInitCommand
                : systemSettingStore.getRuntimeAgentInitCommand(normalizedAgent);
        SystemSetting initCommandSetting = systemSettingStore.updateRuntimeAgentInitCommand(
                normalizedAgent, normalizedInitCommand, actorId);

        boolean normalizedAutoInitWhenNoRule = autoInitWhenNoRule != null
                ? autoInitWhenNoRule
                : systemSettingStore.isRuntimeAgentAutoInitWhenNoRule(normalizedAgent);
        SystemSetting autoInitWhenNoRuleSetting = systemSettingStore.updateRuntimeAgentAutoInitWhenNoRule(
                normalizedAgent, normalizedAutoInitWhenNoRule, actorId);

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

        systemSettingStore.latestOf(
                workspaceSetting, codingAgentSetting, aiTimeoutSetting,
                allowParallelRunsSetting, promptLanguageSetting, launchCommandSetting,
                initCommandSetting, autoInitWhenNoRuleSetting, settingsJsonSetting, settingsJsonEnabledSetting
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
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
            String localGitUsername,
            String localGitEmail,
            String actorId
    ) {
        systemSettingStore.upsert(SettingsService.CATALOG_REPO_URL_KEY,
                catalogRepoUrl == null ? "" : catalogRepoUrl.trim(), actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_DEFAULT_BRANCH_KEY,
                normalizer.normalizeBranch(catalogDefaultBranch), actorId);
        boolean resolvedVerifyChecksum = catalogVerifyChecksum != null
                ? catalogVerifyChecksum
                : systemSettingStore.isCatalogVerifyChecksum();
        systemSettingStore.upsert(SettingsService.CATALOG_VERIFY_CHECKSUM_KEY,
                Boolean.toString(resolvedVerifyChecksum), actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_PUBLISH_MODE_KEY,
                normalizer.normalizePublishMode(publishMode), actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY,
                gitSshPrivateKey == null ? "" : gitSshPrivateKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PUBLIC_KEY,
                gitSshPublicKey == null ? "" : gitSshPublicKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PASSPHRASE,
                gitSshPassphrase == null ? "" : gitSshPassphrase, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_CERTIFICATE,
                gitCertificate == null ? "" : gitCertificate, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_CERTIFICATE_KEY,
                gitCertificateKey == null ? "" : gitCertificateKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_USERNAME_KEY,
                gitUsername == null ? "" : gitUsername.trim(), actorId);

        String normalizedScmApiToken = normalizer.trimToEmpty(scmApiToken);
        if (normalizedScmApiToken.isBlank()) {
            normalizedScmApiToken = normalizer.trimToEmpty(gitPasswordOrPat);
        }
        String normalizedScmProvider = normalizer.normalizeScmProvider(scmProvider);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_PASSWORD_KEY, "", actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_SCM_PROVIDER_KEY, normalizedScmProvider, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_SCM_API_BASE_URL_KEY,
                normalizer.normalizeScmApiBaseUrl(normalizedScmProvider, scmApiBaseUrl), actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_SCM_API_TOKEN_KEY, normalizedScmApiToken, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_LOCAL_GIT_USERNAME_KEY,
                normalizer.normalizeLocalGitUsername(localGitUsername), actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_LOCAL_GIT_EMAIL_KEY,
                normalizer.normalizeLocalGitEmail(localGitEmail), actorId);

        return getRuntimeSettings();
    }

    private boolean isPrPublishModeAvailable() {
        String apiBaseUrl = normalizer.trimToEmpty(
                systemSettingStore.findSetting(SettingsService.CATALOG_SCM_API_BASE_URL_KEY)
                        .map(SystemSetting::getSettingValue).orElse(""));
        String apiToken = normalizer.trimToEmpty(
                systemSettingStore.findSetting(SettingsService.CATALOG_SCM_API_TOKEN_KEY)
                        .map(SystemSetting::getSettingValue).orElse(""));
        return !apiBaseUrl.isBlank() && !apiToken.isBlank();
    }

    // ── Map extraction helpers ────────────────────────────────────────────────

    private String str(Map<String, SystemSetting> m, String key, String def) {
        SystemSetting s = m.get(key);
        return (s == null || s.getSettingValue() == null) ? def : s.getSettingValue();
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
