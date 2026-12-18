package ru.hgd.sdlc.application.settings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class RuntimeSettingsAssembler {

    private static final Logger log = LoggerFactory.getLogger(RuntimeSettingsAssembler.class);
    /** Значение настройки-секрета хранится ссылкой на зашифрованное значение, а не открытым текстом. */
    static final String SECRET_REFERENCE_PREFIX = "encdb://";
    /**
     * Ключи настроек, значение которых — секрет каталога (закрытые ключи и их парольная фраза):
     * в {@code system_settings} лежит только ссылка.
     */
    static final Set<String> SECRET_SETTING_KEYS = Set.of(
            SettingsService.CATALOG_GIT_CERTIFICATE_KEY,
            SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY,
            SettingsService.CATALOG_GIT_SSH_PASSPHRASE);

    private final SystemSettingStore systemSettingStore;
    private final SettingsNormalizer normalizer;
    private final AgentTemplateLoader agentTemplateLoader;
    private final ScmProviderConfigService scmProviderConfigService;
    private final ApplicationEventPublisher eventPublisher;
    private final CatalogDestinationChangeGuard catalogDestinationGuard;
    @Value(WorkerExecutionMode.MANAGED_EXPRESSION)
    private boolean ownedWorkerEnabled;
    @Autowired(required = false)
    private CatalogMirrorCleanup catalogCleanup;
    @Autowired(required = false)
    private WorkerModelCatalogStore modelCatalog;
    /** Хранилище секретов адаптеров: в нём же лежат закрытые ключи каталога и их парольная фраза. */
    @Autowired(required = false)
    private SecretStorePort secretStore;

    @Value("${hgsdlc.application.role:standalone}")
    private String applicationRole;

    private final java.util.concurrent.locks.ReentrantLock runtimeUpdateLock = new java.util.concurrent.locks.ReentrantLock();

    /** Like ACP admission, runtime coordination is local to this application instance. */
    private Runnable lockRuntimeUpdate() {
        runtimeUpdateLock.lock();
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) { runtimeUpdateLock.unlock(); }
                    });
            return () -> {};
        }
        return runtimeUpdateLock::unlock;
    }

    record ModelCatalogFingerprint(
            String codingAgent,
            String agentLaunchCommand,
            String agentSettingsJson,
            boolean agentSettingsJsonEnabled,
            boolean agentLoginShellEnabled
    ) {
        static ModelCatalogFingerprint from(SettingsService.RuntimeSettings settings) {
            return new ModelCatalogFingerprint(
                    settings.codingAgent(),
                    settings.agentLaunchCommand(),
                    settings.agentSettingsJsonEnabled() ? settings.agentSettingsJson() : "",
                    settings.agentSettingsJsonEnabled(),
                    settings.agentLoginShellEnabled()
            );
        }
    }

    @Transactional(readOnly = true)
    public SettingsService.RuntimeSettings getRuntimeSettings() {
        return readRuntimeSettingsSnapshot();
    }

    /**
     * Snapshot read for INTERNAL callers inside this class: runs in the caller's transaction
     * (self-invocation would bypass the proxy annotation anyway) — which is exactly what the
     * update paths need, since they must see their own not-yet-committed upserts to build the
     * fingerprint comparison and the returned "updated" snapshot.
     */
    private SettingsService.RuntimeSettings readRuntimeSettingsSnapshot() {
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

        SystemSetting latest = systemSettingStore.latestOf(all.values());

        return new SettingsService.RuntimeSettings(
                strOr(all, SettingsService.WORKSPACE_ROOT_KEY, "/tmp/workspace"),
                codingAgent,
                normalizer.normalizeDefaultCodingModel(str(all, SettingsService.DEFAULT_CODING_MODEL_KEY, null)),
                intOr(all, SettingsService.AI_TIMEOUT_SECONDS_KEY, 900),
                normalizer.resolveAcpIdleTimeoutSeconds(str(all, SettingsService.ACP_IDLE_TIMEOUT_SECONDS_KEY, null)),
                normalizer.resolveAcpGateIdleTimeoutSeconds(str(all, SettingsService.ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY, null)),
                intOr(all, SettingsService.ACP_MAX_LIVE_PROCESSES_KEY, 4),
                intOr(all, SettingsService.ASSISTANT_MAX_SESSIONS_KEY, 2),
                AcpCapacityLimits.from(all).benchmark(),
                intOr(all, SettingsService.ASSISTANT_CHARS_PER_TOKEN_KEY, 3),
                intOr(all, SettingsService.ASSISTANT_STALENESS_MARGIN_TOKENS_KEY, 130000),
                intOr(all, SettingsService.ASSISTANT_TURN_TIMEOUT_SECONDS_KEY, 600),
                normalizer.resolveDiskMinFreeGb(str(all, SettingsService.DISK_MIN_FREE_GB_KEY, null)),
                normalizer.resolveWorkspaceRetentionDaysTerminal(str(all, SettingsService.WORKSPACE_RETENTION_DAYS_TERMINAL_KEY, null)),
                normalizer.resolveWorkspaceRetentionDaysActive(str(all, SettingsService.WORKSPACE_RETENTION_DAYS_ACTIVE_KEY, null)),
                normalizer.resolveWorkspaceCleanupCron(str(all, SettingsService.WORKSPACE_CLEANUP_CRON_KEY, null)),
                normalizer.resolveServerMetricIntervalSeconds(str(all, SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY, null)),
                normalizer.resolveServerMetricRetentionDays(str(all, SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY, null)),
                boolOr(all, SettingsService.ALLOW_PARALLEL_RUNS_KEY, false),
                promptLanguage(all),
                launchCommand,
                strOr(all, settingsJsonKey, ""),
                agentTemplateLoader.loadTemplate(codingAgent),
                boolOr(all, settingsJsonEnabledKey, false),
                boolOr(all, SettingsService.AGENT_LOGIN_SHELL_ENABLED_KEY, true),
                strOr(all, SettingsService.BENCH_JUDGE_FLOW_KEY, null),
                strOr(all, SettingsService.CATALOG_REPO_URL_KEY, ""),
                strOr(all, SettingsService.CATALOG_DEFAULT_BRANCH_KEY, ""),
                boolOr(all, SettingsService.CATALOG_VERIFY_CHECKSUM_KEY, true),
                normalizer.normalizePublishMode(str(all, SettingsService.CATALOG_PUBLISH_MODE_KEY, null)),
                revealSecret(strOr(all, SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY, "")),
                strOr(all, SettingsService.CATALOG_GIT_SSH_PUBLIC_KEY, ""),
                revealSecret(strOr(all, SettingsService.CATALOG_GIT_SSH_PASSPHRASE, "")),
                strOr(all, SettingsService.CATALOG_GIT_CERTIFICATE, ""),
                revealSecret(strOr(all, SettingsService.CATALOG_GIT_CERTIFICATE_KEY, "")),
                uuidOrNull(str(all, SettingsService.CATALOG_SCM_PROVIDER_ID_KEY, null)),
                normalizer.normalizeLocalGitUsername(str(all, SettingsService.GIT_LOCAL_IDENTITY_NAME_KEY, null)),
                normalizer.normalizeLocalGitEmail(str(all, SettingsService.GIT_LOCAL_IDENTITY_EMAIL_KEY, null)),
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

    @Transactional
    public SettingsService.RuntimeSettings updateRuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            String defaultCodingModel,
            int aiTimeoutSeconds,
            Integer acpIdleTimeoutSeconds,
            Integer acpGateIdleTimeoutSeconds,
            Integer acpMaxLiveProcesses,
            Integer assistantMaxSessions,
            Integer assistantCharsPerToken,
            Integer assistantStalenessMarginTokens,
            Boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentSettingsJson,
            Boolean agentSettingsJsonEnabled,
            Boolean agentLoginShellEnabled,
            String actorId
    ) {
        return updateRuntimeSettings(
                workspaceRoot,
                codingAgent,
                defaultCodingModel,
                aiTimeoutSeconds,
                acpIdleTimeoutSeconds,
                acpGateIdleTimeoutSeconds,
                acpMaxLiveProcesses,
                assistantMaxSessions,
                null,
                assistantCharsPerToken,
                assistantStalenessMarginTokens,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                allowParallelRuns,
                promptLanguage,
                agentLaunchCommand,
                agentSettingsJson,
                agentSettingsJsonEnabled,
                agentLoginShellEnabled,
                null,
                actorId
        );
    }

    @Transactional
    public SettingsService.RuntimeSettings updateRuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            String defaultCodingModel,
            Integer aiTimeoutSeconds,
            Integer acpIdleTimeoutSeconds,
            Integer acpGateIdleTimeoutSeconds,
            Integer acpMaxLiveProcesses,
            Integer assistantMaxSessions,
            Integer benchmarkMaxSessions,
            Integer assistantCharsPerToken,
            Integer assistantStalenessMarginTokens,
            Integer assistantTurnTimeoutSeconds,
            Integer diskMinFreeGb,
            Integer workspaceRetentionDaysTerminal,
            Integer workspaceRetentionDaysActive,
            String workspaceCleanupCron,
            Integer serverMetricIntervalSeconds,
            Integer serverMetricRetentionDays,
            Boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentSettingsJson,
            Boolean agentSettingsJsonEnabled,
            Boolean agentLoginShellEnabled,
            String benchJudgeFlow,
            String actorId
    ) {
        Runnable unlock = lockRuntimeUpdate();
        try {
            SystemSetting revision = systemSettingStore.lockExecutionRevision();
            SettingsService.RuntimeSettings before = readRuntimeSettingsSnapshot();
            int total = acpMaxLiveProcesses == null ? before.acpMaxLiveProcesses() : normalizer.normalizeAcpMaxLiveProcesses(acpMaxLiveProcesses);
            int assistant = assistantMaxSessions == null ? before.assistantMaxSessions() : normalizer.normalizeAssistantMaxSessions(assistantMaxSessions);
            int benchmark = benchmarkMaxSessions == null ? before.benchmarkMaxSessions() : normalizer.normalizeBenchmarkMaxSessions(benchmarkMaxSessions);
            if (acpMaxLiveProcesses != null || assistantMaxSessions != null || benchmarkMaxSessions != null) {
                if (assistant + benchmark >= total) {
                    throw new ValidationException("assistant_max_sessions + benchmark_max_sessions must be less than acp_max_live_processes");
                }
            }
            ModelCatalogFingerprint modelCatalogBefore = ModelCatalogFingerprint.from(before);
            String resolvedWorkspaceRoot = workspaceRoot != null
                    ? workspaceRoot
                    : systemSettingStore.getWorkspaceRoot();
            SystemSetting workspaceSetting = systemSettingStore.updateWorkspaceRoot(resolvedWorkspaceRoot, actorId);
            String resolvedCodingAgent = codingAgent != null
                    ? codingAgent
                    : systemSettingStore.getRuntimeCodingAgent();
            SystemSetting codingAgentSetting = systemSettingStore.updateRuntimeCodingAgent(resolvedCodingAgent, actorId);
            String resolvedDefaultCodingModel = defaultCodingModel != null
                    ? defaultCodingModel
                    : systemSettingStore.getDefaultCodingModel();
            SystemSetting defaultCodingModelSetting = systemSettingStore.updateDefaultCodingModel(
                    resolvedDefaultCodingModel, actorId);
            int resolvedAiTimeoutSeconds = aiTimeoutSeconds != null
                    ? aiTimeoutSeconds
                    : systemSettingStore.getAiTimeoutSeconds();
            SystemSetting aiTimeoutSetting = systemSettingStore.updateAiTimeoutSeconds(resolvedAiTimeoutSeconds, actorId);
            int normalizedAcpIdleTimeoutSeconds = acpIdleTimeoutSeconds != null
                    ? acpIdleTimeoutSeconds
                    : systemSettingStore.getAcpIdleTimeoutSeconds();
            SystemSetting acpIdleTimeoutSetting = systemSettingStore.updateAcpIdleTimeoutSeconds(
                    normalizedAcpIdleTimeoutSeconds, actorId);
            int normalizedAcpGateIdleTimeoutSeconds = acpGateIdleTimeoutSeconds != null
                    ? acpGateIdleTimeoutSeconds
                    : systemSettingStore.getAcpGateIdleTimeoutSeconds();
            SystemSetting acpGateIdleTimeoutSetting = systemSettingStore.updateAcpGateIdleTimeoutSeconds(
                    normalizedAcpGateIdleTimeoutSeconds, actorId);
            int normalizedAcpMaxLiveProcesses = acpMaxLiveProcesses != null
                    ? acpMaxLiveProcesses
                    : systemSettingStore.getAcpMaxLiveProcesses();
            SystemSetting acpMaxLiveProcessesSetting = systemSettingStore.updateAcpMaxLiveProcesses(
                    normalizedAcpMaxLiveProcesses, actorId);
            int normalizedAssistantMaxSessions = assistantMaxSessions != null
                    ? assistantMaxSessions
                    : systemSettingStore.getAssistantMaxSessions();
            SystemSetting assistantMaxSessionsSetting = systemSettingStore.updateAssistantMaxSessions(
                    normalizedAssistantMaxSessions, actorId);
            systemSettingStore.updateBenchmarkMaxSessions(benchmark, actorId);
            int normalizedAssistantCharsPerToken = assistantCharsPerToken != null
                    ? assistantCharsPerToken
                    : systemSettingStore.getAssistantCharsPerToken();
            SystemSetting assistantCharsPerTokenSetting = systemSettingStore.updateAssistantCharsPerToken(
                    normalizedAssistantCharsPerToken, actorId);
            int normalizedAssistantStalenessMarginTokens = assistantStalenessMarginTokens != null
                    ? assistantStalenessMarginTokens
                    : systemSettingStore.getAssistantStalenessMarginTokens();
            SystemSetting assistantStalenessMarginTokensSetting = systemSettingStore.updateAssistantStalenessMarginTokens(
                    normalizedAssistantStalenessMarginTokens, actorId);
            int normalizedAssistantTurnTimeoutSeconds = assistantTurnTimeoutSeconds != null
                    ? assistantTurnTimeoutSeconds
                    : systemSettingStore.getAssistantTurnTimeoutSeconds();
            SystemSetting assistantTurnTimeoutSetting = systemSettingStore.updateAssistantTurnTimeoutSeconds(
                    normalizedAssistantTurnTimeoutSeconds, actorId);
            int normalizedDiskMinFreeGb = diskMinFreeGb != null
                    ? diskMinFreeGb
                    : systemSettingStore.getDiskMinFreeGb();
            SystemSetting diskMinFreeGbSetting = systemSettingStore.updateDiskMinFreeGb(
                    normalizedDiskMinFreeGb, actorId);
            int normalizedWorkspaceRetentionDaysTerminal = workspaceRetentionDaysTerminal != null
                    ? workspaceRetentionDaysTerminal
                    : systemSettingStore.getWorkspaceRetentionDaysTerminal();
            SystemSetting workspaceRetentionDaysTerminalSetting = systemSettingStore.updateWorkspaceRetentionDaysTerminal(
                    normalizedWorkspaceRetentionDaysTerminal, actorId);
            int normalizedWorkspaceRetentionDaysActive = workspaceRetentionDaysActive != null
                    ? workspaceRetentionDaysActive
                    : systemSettingStore.getWorkspaceRetentionDaysActive();
            SystemSetting workspaceRetentionDaysActiveSetting = systemSettingStore.updateWorkspaceRetentionDaysActive(
                    normalizedWorkspaceRetentionDaysActive, actorId);
            SystemSetting workspaceCleanupCronSetting = workspaceCleanupCron == null
                    ? null
                    : systemSettingStore.updateWorkspaceCleanupCron(workspaceCleanupCron, actorId);
            int normalizedServerMetricIntervalSeconds = serverMetricIntervalSeconds != null
                    ? serverMetricIntervalSeconds
                    : systemSettingStore.getServerMetricIntervalSeconds();
            SystemSetting serverMetricIntervalSecondsSetting = systemSettingStore.updateServerMetricIntervalSeconds(
                    normalizedServerMetricIntervalSeconds, actorId);
            int normalizedServerMetricRetentionDays = serverMetricRetentionDays != null
                    ? serverMetricRetentionDays
                    : systemSettingStore.getServerMetricRetentionDays();
            SystemSetting serverMetricRetentionDaysSetting = systemSettingStore.updateServerMetricRetentionDays(
                    normalizedServerMetricRetentionDays, actorId);
            boolean normalizedAllowParallelRuns = allowParallelRuns != null
                    ? allowParallelRuns
                    : systemSettingStore.isAllowParallelRuns();
            SystemSetting allowParallelRunsSetting = systemSettingStore.updateAllowParallelRuns(normalizedAllowParallelRuns, actorId);
            String resolvedPromptLanguage = promptLanguage != null
                    ? promptLanguage
                    : currentSettingValue(SettingsService.PROMPT_LANGUAGE_KEY);
            SystemSetting promptLanguageSetting = systemSettingStore.updatePromptLanguage(resolvedPromptLanguage, actorId);

            String normalizedAgent = normalizer.normalizeCodingAgent(codingAgentSetting.getSettingValue());
            String resolvedAgentLaunchCommand = agentLaunchCommand != null
                    ? agentLaunchCommand
                    : systemSettingStore.getRuntimeAgentLaunchCommand(normalizedAgent);
            SystemSetting launchCommandSetting = systemSettingStore.updateRuntimeAgentLaunchCommand(
                    normalizedAgent, resolvedAgentLaunchCommand, actorId);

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

            // null = «не менять»; пустая строка = судья не настроен (частичный PUT)
            String resolvedBenchJudgeFlow = benchJudgeFlow != null
                    ? benchJudgeFlow
                    : currentSettingValue(SettingsService.BENCH_JUDGE_FLOW_KEY);
            SystemSetting benchJudgeFlowSetting = systemSettingStore.updateBenchJudgeFlow(
                    resolvedBenchJudgeFlow, actorId);

            systemSettingStore.latestOf(
                    workspaceSetting, codingAgentSetting, defaultCodingModelSetting, aiTimeoutSetting,
                    acpIdleTimeoutSetting, acpGateIdleTimeoutSetting, acpMaxLiveProcessesSetting,
                    assistantMaxSessionsSetting, assistantCharsPerTokenSetting, assistantStalenessMarginTokensSetting,
                    assistantTurnTimeoutSetting,
                    diskMinFreeGbSetting, workspaceRetentionDaysTerminalSetting, workspaceRetentionDaysActiveSetting,
                    workspaceCleanupCronSetting, serverMetricIntervalSecondsSetting, serverMetricRetentionDaysSetting,
                    allowParallelRunsSetting, promptLanguageSetting, launchCommandSetting,
                    settingsJsonSetting, settingsJsonEnabledSetting,
                    loginShellEnabledSetting, benchJudgeFlowSetting
            );

            systemSettingStore.advanceExecutionRevision(revision, actorId);
            SettingsService.RuntimeSettings updated = readRuntimeSettingsSnapshot();
            if (eventPublisher != null && !before.workspaceCleanupCron().equals(updated.workspaceCleanupCron())) {
                eventPublisher.publishEvent(new WorkspaceCleanupScheduleChanged());
            }
            boolean modelCatalogChanged = !modelCatalogBefore.equals(ModelCatalogFingerprint.from(updated));
            if (modelCatalogChanged && modelCatalog != null) {
                if (before.agentLoginShellEnabled() != updated.agentLoginShellEnabled()) {
                    CodingAgents.SUPPORTED.stream().sorted().forEach(modelCatalog::clearConfiguration);
                } else {
                    modelCatalog.clearConfiguration(before.codingAgent());
                    if (!before.codingAgent().equals(updated.codingAgent())) {
                        modelCatalog.clearConfiguration(updated.codingAgent());
                    }
                }
            }
            if (eventPublisher != null && (!ownedWorkerEnabled || "api".equalsIgnoreCase(applicationRole.trim()))) {
                eventPublisher.publishEvent(new RuntimeSettingsUpdatedEvent(modelCatalogChanged,
                        new AcpCapacityLimits(updated.acpMaxLiveProcesses(), updated.assistantMaxSessions(), updated.benchmarkMaxSessions())));
            }
            return updated;
        } finally {
            unlock.run();
        }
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
            UUID catalogScmProviderId,
            String localGitUsername,
            String localGitEmail,
            String actorId
    ) {
        SystemSetting revision = systemSettingStore.lockExecutionRevision();
        // секрет, записанный открытым текстом до защиты, тем же сохранением уходит в зашифрованное хранилище
        protectLegacySettingSecrets(actorId);
        String previousCatalogRepoUrl = currentSettingValue(SettingsService.CATALOG_REPO_URL_KEY);
        String resolvedCatalogRepoUrl = catalogRepoUrl == null ? previousCatalogRepoUrl : catalogRepoUrl.trim();
        String previousCatalogDefaultBranch = currentSettingValue(SettingsService.CATALOG_DEFAULT_BRANCH_KEY);
        String resolvedCatalogDefaultBranch = catalogDefaultBranch == null
                ? previousCatalogDefaultBranch
                : normalizer.normalizeBranch(catalogDefaultBranch);
        UUID currentCatalogScmProviderId = uuidOrNull(currentSettingValue(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY));
        UUID resolvedCatalogScmProviderId = catalogScmProviderId == null
                ? currentCatalogScmProviderId
                : catalogScmProviderId;
        if (!previousCatalogRepoUrl.trim().equals(resolvedCatalogRepoUrl.trim())
                || !previousCatalogDefaultBranch.trim().equals(resolvedCatalogDefaultBranch.trim())
                || !Objects.equals(currentCatalogScmProviderId, resolvedCatalogScmProviderId)) {
            catalogDestinationGuard.requireChangeAllowed();
        }
        if (catalogCleanup != null) {
            catalogCleanup.prepareSettingsChange(previousCatalogRepoUrl, resolvedCatalogRepoUrl);
        }
        String resolvedPublishMode = publishMode == null
                ? systemSettingStore.getCatalogPublishMode()
                : normalizer.normalizePublishMode(publishMode);
        String resolvedGitSshPrivateKey = protectIfGiven(SettingsService.CATALOG_GIT_SSH_PRIVATE_KEY, gitSshPrivateKey);
        String resolvedGitSshPublicKey = gitSshPublicKey == null
                ? currentSettingValue(SettingsService.CATALOG_GIT_SSH_PUBLIC_KEY)
                : gitSshPublicKey;
        String resolvedGitSshPassphrase = protectIfGiven(SettingsService.CATALOG_GIT_SSH_PASSPHRASE, gitSshPassphrase);
        String resolvedGitCertificate = gitCertificate == null
                ? currentSettingValue(SettingsService.CATALOG_GIT_CERTIFICATE)
                : gitCertificate;
        String resolvedGitCertificateKey = protectIfGiven(SettingsService.CATALOG_GIT_CERTIFICATE_KEY, gitCertificateKey);
        if (resolvedCatalogScmProviderId != null && scmProviderConfigService != null) {
            if (resolvedCatalogScmProviderId.equals(currentCatalogScmProviderId)) {
                scmProviderConfigService.validateExists(resolvedCatalogScmProviderId);
            } else {
                scmProviderConfigService.getRequired(resolvedCatalogScmProviderId);
            }
        }

        String resolvedLocalGitUsername = localGitUsername == null
                ? systemSettingStore.getLocalGitIdentityName()
                : normalizer.normalizeLocalGitUsername(localGitUsername);
        String resolvedLocalGitEmail = localGitEmail == null
                ? systemSettingStore.getLocalGitIdentityEmail()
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
        systemSettingStore.upsert(
                SettingsService.CATALOG_SCM_PROVIDER_ID_KEY,
                resolvedCatalogScmProviderId == null ? "" : resolvedCatalogScmProviderId.toString(),
                actorId
        );
        systemSettingStore.upsert(SettingsService.GIT_LOCAL_IDENTITY_NAME_KEY,
                resolvedLocalGitUsername, actorId);
        systemSettingStore.upsert(SettingsService.GIT_LOCAL_IDENTITY_EMAIL_KEY,
                resolvedLocalGitEmail, actorId);

        systemSettingStore.advanceExecutionRevision(revision, actorId);
        return readRuntimeSettingsSnapshot();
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

    /**
     * При старте узла секрет настройки, записанный открытым текстом (до защиты), переносится
     * в зашифрованное хранилище. Повторный запуск ничего не меняет.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void protectLegacySettingSecretsAtStartup() {
        if (secretStore == null) {
            return;
        }
        systemSettingStore.lockExecutionRevision();
        try {
            int moved = protectLegacySettingSecrets("system");
            if (moved > 0) {
                log.info("setting_secrets_protected count={}", moved);
            }
        } catch (RuntimeException failure) {
            // значение остаётся как было; перенос повторится при следующем старте или сохранении настроек
            log.warn("setting_secrets_not_protected failure={}", failure.getClass().getSimpleName());
        }
    }

    /** Вызывается под замком правки настроек: открытое значение заменяется ссылкой, пустое и ссылка не трогаются. */
    int protectLegacySettingSecrets(String actorId) {
        if (secretStore == null) {
            return 0;
        }
        int moved = 0;
        for (String key : SECRET_SETTING_KEYS) {
            String stored = currentSettingValue(key);
            if (stored.isBlank() || isSecretReference(stored)) {
                continue;
            }
            systemSettingStore.upsert(key, secretStore.store(stored.getBytes(StandardCharsets.UTF_8)), actorId);
            moved++;
        }
        return moved;
    }

    /** Секретная настройка остаётся прежней, если в запросе не задана; заданная — защищается. */
    private String protectIfGiven(String key, String value) {
        String previous = currentSettingValue(key);
        return value == null ? previous : protectSecret(value, previous);
    }

    /** Новое значение секрета — ссылкой; пустое очищает настройку. Прежняя ссылка удаляется. */
    private String protectSecret(String value, String previousReference) {
        String reference = value == null || value.isBlank() ? "" : secretStore().store(value.getBytes(StandardCharsets.UTF_8));
        if (isSecretReference(previousReference) && !previousReference.equals(reference)) {
            secretStore().delete(previousReference.trim());
        }
        return reference;
    }

    /** Открытое значение секрета для нужд продукта: ссылка раскрывается, записанный открытым текстом — как есть. */
    private String revealSecret(String stored) {
        if (stored == null || !isSecretReference(stored)) {
            return stored;
        }
        try {
            return new String(secretStore().resolve(stored.trim()), StandardCharsets.UTF_8);
        } catch (RuntimeException unreadable) {
            // ключ шифрования сменён или потерян: значение недоступно, настройка читается пустой — ключ вводят заново
            log.warn("setting_secret_unreadable keys={}", SECRET_SETTING_KEYS);
            return "";
        }
    }

    private SecretStorePort secretStore() {
        if (secretStore == null) {
            // секрет не сохраняется открытым текстом: без хранилища настройка недоступна для записи
            throw new IllegalStateException("Secret store is not available");
        }
        return secretStore;
    }

    static boolean isSecretReference(String value) {
        return value != null && value.trim().startsWith(SECRET_REFERENCE_PREFIX);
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
