package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Component
public class RuntimeSettingsAssembler {

    private final SystemSettingStore systemSettingStore;
    private final SettingsNormalizer normalizer;

    public RuntimeSettingsAssembler(SystemSettingStore systemSettingStore, SettingsNormalizer normalizer) {
        this.systemSettingStore = systemSettingStore;
        this.normalizer = normalizer;
    }

    @Transactional(readOnly = true)
    public SettingsService.RuntimeSettings getRuntimeSettings() {
        Optional<SystemSetting> workspaceSetting = systemSettingStore.getWorkspaceRootSetting();
        Optional<SystemSetting> codingAgentSetting = systemSettingStore.getRuntimeCodingAgentSetting();
        Optional<SystemSetting> aiTimeoutSetting = systemSettingStore.getAiTimeoutSecondsSetting();
        Optional<SystemSetting> allowParallelRunsSetting = systemSettingStore.getAllowParallelRunsSetting();
        Optional<SystemSetting> promptLanguageSetting = systemSettingStore.getPromptLanguageSetting();
        Optional<SystemSetting> catalogRepoUrlSetting = systemSettingStore.getCatalogRepoUrlSetting();
        Optional<SystemSetting> catalogBranchSetting = systemSettingStore.getCatalogDefaultBranchSetting();
        Optional<SystemSetting> catalogVerifyChecksumSetting = systemSettingStore.getCatalogVerifyChecksumSetting();
        Optional<SystemSetting> publishModeSetting = systemSettingStore.getCatalogPublishModeSetting();
        Optional<SystemSetting> scmProviderSetting = systemSettingStore.findSetting(SettingsService.CATALOG_SCM_PROVIDER_KEY);
        Optional<SystemSetting> scmApiBaseUrlSetting = systemSettingStore.findSetting(SettingsService.CATALOG_SCM_API_BASE_URL_KEY);
        Optional<SystemSetting> scmApiTokenSetting = systemSettingStore.findSetting(SettingsService.CATALOG_SCM_API_TOKEN_KEY);
        Optional<SystemSetting> localGitUserSetting = systemSettingStore.findSetting(SettingsService.CATALOG_LOCAL_GIT_USERNAME_KEY);
        Optional<SystemSetting> localGitEmailSetting = systemSettingStore.findSetting(SettingsService.CATALOG_LOCAL_GIT_EMAIL_KEY);

        String codingAgent = systemSettingStore.getRuntimeCodingAgent();

        Optional<SystemSetting> agentLaunchCommandSetting = systemSettingStore.getRuntimeAgentLaunchCommandSetting(codingAgent);
        Optional<SystemSetting> agentInitCommandSetting = systemSettingStore.getRuntimeAgentInitCommandSetting(codingAgent);
        Optional<SystemSetting> agentAutoInitWhenNoRuleSetting = systemSettingStore.getRuntimeAgentAutoInitWhenNoRuleSetting(codingAgent);
        Optional<SystemSetting> agentSettingsJsonSetting = systemSettingStore.getRuntimeAgentSettingsJsonSetting(codingAgent);
        Optional<SystemSetting> agentSettingsJsonEnabledSetting = systemSettingStore.getRuntimeAgentSettingsJsonEnabledSetting(codingAgent);

        Optional<SystemSetting> sshPrivateSetting = systemSettingStore.findSetting(SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY);
        Optional<SystemSetting> sshPublicSetting = systemSettingStore.findSetting(SettingsService.CATALOG_GIT_SSH_PUBLIC_KEY);
        Optional<SystemSetting> sshPassphraseSetting = systemSettingStore.findSetting(SettingsService.CATALOG_GIT_SSH_PASSPHRASE);
        Optional<SystemSetting> certificateSetting = systemSettingStore.findSetting(SettingsService.CATALOG_GIT_CERTIFICATE);
        Optional<SystemSetting> certificateKeySetting = systemSettingStore.findSetting(SettingsService.CATALOG_GIT_CERTIFICATE_KEY);
        Optional<SystemSetting> gitUsernameSetting = systemSettingStore.findSetting(SettingsService.CATALOG_GIT_USERNAME_KEY);

        SystemSetting latestSetting = systemSettingStore.latestOf(
                workspaceSetting.orElse(null),
                codingAgentSetting.orElse(null),
                aiTimeoutSetting.orElse(null),
                allowParallelRunsSetting.orElse(null),
                promptLanguageSetting.orElse(null),
                catalogRepoUrlSetting.orElse(null),
                catalogBranchSetting.orElse(null),
                catalogVerifyChecksumSetting.orElse(null),
                publishModeSetting.orElse(null),
                scmProviderSetting.orElse(null),
                scmApiBaseUrlSetting.orElse(null),
                scmApiTokenSetting.orElse(null),
                localGitUserSetting.orElse(null),
                localGitEmailSetting.orElse(null),
                agentLaunchCommandSetting.orElse(null),
                agentInitCommandSetting.orElse(null),
                agentAutoInitWhenNoRuleSetting.orElse(null),
                agentSettingsJsonSetting.orElse(null),
                agentSettingsJsonEnabledSetting.orElse(null),
                sshPrivateSetting.orElse(null),
                sshPublicSetting.orElse(null),
                sshPassphraseSetting.orElse(null),
                certificateSetting.orElse(null),
                certificateKeySetting.orElse(null),
                gitUsernameSetting.orElse(null)
        );

        return new SettingsService.RuntimeSettings(
                systemSettingStore.getWorkspaceRoot(),
                codingAgent,
                systemSettingStore.getAiTimeoutSeconds(),
                systemSettingStore.isAllowParallelRuns(),
                systemSettingStore.getPromptLanguage(),
                systemSettingStore.getRuntimeAgentLaunchCommand(codingAgent),
                systemSettingStore.getRuntimeAgentInitCommand(codingAgent),
                systemSettingStore.isRuntimeAgentAutoInitWhenNoRule(codingAgent),
                systemSettingStore.getRuntimeAgentSettingsJson(codingAgent),
                systemSettingStore.getRuntimeAgentSettingsJsonTemplate(codingAgent),
                systemSettingStore.isRuntimeAgentSettingsJsonEnabled(codingAgent),
                systemSettingStore.getCatalogRepoUrl(),
                systemSettingStore.getCatalogDefaultBranch(),
                systemSettingStore.isCatalogVerifyChecksum(),
                systemSettingStore.getCatalogPublishMode(),
                sshPrivateSetting.map(SystemSetting::getSettingValue).orElse(""),
                sshPublicSetting.map(SystemSetting::getSettingValue).orElse(""),
                sshPassphraseSetting.map(SystemSetting::getSettingValue).orElse(""),
                certificateSetting.map(SystemSetting::getSettingValue).orElse(""),
                certificateKeySetting.map(SystemSetting::getSettingValue).orElse(""),
                gitUsernameSetting.map(SystemSetting::getSettingValue).orElse(""),
                "",
                systemSettingStore.getCatalogScmProvider(),
                systemSettingStore.getCatalogScmApiBaseUrl(),
                systemSettingStore.getCatalogScmApiToken(),
                systemSettingStore.getCatalogLocalGitUsername(),
                systemSettingStore.getCatalogLocalGitEmail(),
                latestSetting == null ? null : latestSetting.getUpdatedAt(),
                latestSetting == null ? null : latestSetting.getUpdatedBy()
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
                normalizedAgent,
                agentLaunchCommand,
                actorId
        );
        String normalizedInitCommand = (agentInitCommand != null && !agentInitCommand.isBlank())
                ? agentInitCommand
                : systemSettingStore.getRuntimeAgentInitCommand(normalizedAgent);
        SystemSetting initCommandSetting = systemSettingStore.updateRuntimeAgentInitCommand(
                normalizedAgent,
                normalizedInitCommand,
                actorId
        );

        boolean normalizedAutoInitWhenNoRule = autoInitWhenNoRule != null
                ? autoInitWhenNoRule
                : systemSettingStore.isRuntimeAgentAutoInitWhenNoRule(normalizedAgent);
        SystemSetting autoInitWhenNoRuleSetting = systemSettingStore.updateRuntimeAgentAutoInitWhenNoRule(
                normalizedAgent,
                normalizedAutoInitWhenNoRule,
                actorId
        );

        String normalizedAgentSettingsJson = agentSettingsJson != null
                ? normalizer.normalizeAgentSettingsJson(agentSettingsJson)
                : systemSettingStore.getRuntimeAgentSettingsJson(normalizedAgent);
        SystemSetting settingsJsonSetting = systemSettingStore.updateRuntimeAgentSettingsJson(
                normalizedAgent,
                normalizedAgentSettingsJson,
                actorId
        );

        boolean normalizedAgentSettingsJsonEnabled = agentSettingsJsonEnabled != null
                ? agentSettingsJsonEnabled
                : systemSettingStore.isRuntimeAgentSettingsJsonEnabled(normalizedAgent);
        SystemSetting settingsJsonEnabledSetting = systemSettingStore.updateRuntimeAgentSettingsJsonEnabled(
                normalizedAgent,
                normalizedAgentSettingsJsonEnabled,
                actorId
        );

        systemSettingStore.latestOf(
                workspaceSetting,
                codingAgentSetting,
                aiTimeoutSetting,
                allowParallelRunsSetting,
                promptLanguageSetting,
                launchCommandSetting,
                initCommandSetting,
                autoInitWhenNoRuleSetting,
                settingsJsonSetting,
                settingsJsonEnabledSetting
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
        systemSettingStore.upsert(
                SettingsService.CATALOG_REPO_URL_KEY,
                catalogRepoUrl == null ? "" : catalogRepoUrl.trim(),
                actorId
        );
        systemSettingStore.upsert(
                SettingsService.CATALOG_DEFAULT_BRANCH_KEY,
                normalizer.normalizeBranch(catalogDefaultBranch),
                actorId
        );
        boolean resolvedVerifyChecksum = catalogVerifyChecksum != null
                ? catalogVerifyChecksum
                : systemSettingStore.isCatalogVerifyChecksum();
        systemSettingStore.upsert(SettingsService.CATALOG_VERIFY_CHECKSUM_KEY, Boolean.toString(resolvedVerifyChecksum), actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_PUBLISH_MODE_KEY, normalizer.normalizePublishMode(publishMode), actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY, gitSshPrivateKey == null ? "" : gitSshPrivateKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PUBLIC_KEY, gitSshPublicKey == null ? "" : gitSshPublicKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_SSH_PASSPHRASE, gitSshPassphrase == null ? "" : gitSshPassphrase, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_CERTIFICATE, gitCertificate == null ? "" : gitCertificate, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_CERTIFICATE_KEY, gitCertificateKey == null ? "" : gitCertificateKey, actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_USERNAME_KEY, gitUsername == null ? "" : gitUsername.trim(), actorId);

        String normalizedScmApiToken = normalizer.trimToEmpty(scmApiToken);
        if (normalizedScmApiToken.isBlank()) {
            normalizedScmApiToken = normalizer.trimToEmpty(gitPasswordOrPat);
        }

        String normalizedScmProvider = normalizer.normalizeScmProvider(scmProvider);
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_PASSWORD_KEY, "", actorId);
        systemSettingStore.upsert(SettingsService.CATALOG_SCM_PROVIDER_KEY, normalizedScmProvider, actorId);
        systemSettingStore.upsert(
                SettingsService.CATALOG_SCM_API_BASE_URL_KEY,
                normalizer.normalizeScmApiBaseUrl(normalizedScmProvider, scmApiBaseUrl),
                actorId
        );
        systemSettingStore.upsert(SettingsService.CATALOG_SCM_API_TOKEN_KEY, normalizedScmApiToken, actorId);
        systemSettingStore.upsert(
                SettingsService.CATALOG_LOCAL_GIT_USERNAME_KEY,
                normalizer.normalizeLocalGitUsername(localGitUsername),
                actorId
        );
        systemSettingStore.upsert(
                SettingsService.CATALOG_LOCAL_GIT_EMAIL_KEY,
                normalizer.normalizeLocalGitEmail(localGitEmail),
                actorId
        );

        return getRuntimeSettings();
    }

    private boolean isPrPublishModeAvailable() {
        SettingsService.RuntimeSettings settings = getRuntimeSettings();
        String apiBaseUrl = normalizer.trimToEmpty(settings.scmApiBaseUrl());
        String apiToken = normalizer.trimToEmpty(settings.scmApiToken());
        return !apiBaseUrl.isBlank() && !apiToken.isBlank();
    }
}
