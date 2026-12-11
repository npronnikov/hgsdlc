package ru.hgd.sdlc.application.settings;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class SystemSettingStore implements ServerMetricSettings {
    public static final String SETTINGS_REVISION_KEY = WorkerExecutionSettings.REVISION_KEY;
    public static final String EXECUTION_PROFILES_KEY = "_internal.execution_profiles";

    private static final String DEFAULT_WORKSPACE_ROOT = "/tmp/workspace";
    private static final String DEFAULT_CODING_AGENT = "qwen";
    private static final int DEFAULT_AI_TIMEOUT_SECONDS = 900;
    private static final int DEFAULT_ACP_MAX_LIVE_PROCESSES = 4;
    private static final int DEFAULT_ASSISTANT_MAX_SESSIONS = 2;
    // Cold-start turns (agent spawn + full page-context prompt, gateway without
    // prompt caching) measured ~3min; 180s cut them mid-flight (ACP_TIMEOUT).
    private static final int DEFAULT_ASSISTANT_TURN_TIMEOUT_SECONDS = 600;
    private static final int DEFAULT_ASSISTANT_CHARS_PER_TOKEN = 3;
    private static final int DEFAULT_ASSISTANT_STALENESS_MARGIN_TOKENS = 130000;
    private static final boolean DEFAULT_ALLOW_PARALLEL_RUNS = false;
    private static final String DEFAULT_PROMPT_LANGUAGE = "en";
    private static final boolean DEFAULT_AGENT_LOGIN_SHELL_ENABLED = true;
    private static final String DEFAULT_CATALOG_REPO_URL = "";
    private static final String DEFAULT_CATALOG_DEFAULT_BRANCH = "";
    private static final boolean DEFAULT_CATALOG_VERIFY_CHECKSUM = true;

    private final SettingsRepository repository;
    private final SettingsNormalizer normalizer;
    private final AgentTemplateLoader agentTemplateLoader;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    public Optional<SystemSetting> findSetting(String key) {
        return repository.findById(key);
    }

    public Optional<Long> findExecutionRevision() {
        return findSetting(SETTINGS_REVISION_KEY).map(ExecutionSettingsRevisions::parse);
    }

    public String getWorkspaceRoot() {
        return repository.findById(SettingsService.WORKSPACE_ROOT_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .orElse(DEFAULT_WORKSPACE_ROOT);
    }

    public Optional<SystemSetting> getWorkspaceRootSetting() {
        return repository.findById(SettingsService.WORKSPACE_ROOT_KEY);
    }

    public String getRuntimeCodingAgent() {
        return repository.findById(SettingsService.CODING_AGENT_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(normalizer::normalizeCodingAgent)
                .orElse(DEFAULT_CODING_AGENT);
    }

    public Optional<SystemSetting> getRuntimeCodingAgentSetting() {
        return repository.findById(SettingsService.CODING_AGENT_KEY);
    }

    public String getRuntimeAgentLaunchCommand(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String settingKey = agentTemplateLoader.agentLaunchCommandKey(normalizedAgent);
        return repository.findById(settingKey)
                .map(SystemSetting::getSettingValue)
                .filter(value -> value != null && !value.isBlank())
                .orElseGet(() -> agentTemplateLoader.defaultAgentLaunchCommand(normalizedAgent));
    }

    public Optional<SystemSetting> getRuntimeAgentLaunchCommandSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentLaunchCommandKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public boolean isRuntimeAgentSettingsJsonEnabled(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return repository.findById(agentTemplateLoader.agentSettingsJsonEnabledKey(normalizedAgent))
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(false);
    }

    public Optional<SystemSetting> getRuntimeAgentSettingsJsonEnabledSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentSettingsJsonEnabledKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public String getRuntimeAgentSettingsJsonTemplate(String codingAgent) {
        return agentTemplateLoader.loadTemplate(normalizer.normalizeCodingAgent(codingAgent));
    }

    public String getRuntimeAgentSettingsJson(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return repository.findById(agentTemplateLoader.agentSettingsJsonKey(normalizedAgent))
                .map(SystemSetting::getSettingValue)
                .orElse("");
    }

    public Optional<SystemSetting> getRuntimeAgentSettingsJsonSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentSettingsJsonKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public int getAiTimeoutSeconds() {
        return repository.findById(SettingsService.AI_TIMEOUT_SECONDS_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(Integer::parseInt)
                .orElse(DEFAULT_AI_TIMEOUT_SECONDS);
    }

    public Optional<SystemSetting> getAiTimeoutSecondsSetting() {
        return repository.findById(SettingsService.AI_TIMEOUT_SECONDS_KEY);
    }

    public int getAcpIdleTimeoutSeconds() {
        return normalizer.resolveAcpIdleTimeoutSeconds(
                repository.findById(SettingsService.ACP_IDLE_TIMEOUT_SECONDS_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public Optional<SystemSetting> getAcpIdleTimeoutSecondsSetting() {
        return repository.findById(SettingsService.ACP_IDLE_TIMEOUT_SECONDS_KEY);
    }

    public int getAcpGateIdleTimeoutSeconds() {
        return normalizer.resolveAcpGateIdleTimeoutSeconds(
                repository.findById(SettingsService.ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public Optional<SystemSetting> getAcpGateIdleTimeoutSecondsSetting() {
        return repository.findById(SettingsService.ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY);
    }

    public int getAcpMaxLiveProcesses() {
        return repository.findById(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(Integer::parseInt)
                .orElse(DEFAULT_ACP_MAX_LIVE_PROCESSES);
    }

    public Optional<SystemSetting> getAcpMaxLiveProcessesSetting() {
        return repository.findById(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY);
    }

    public int getDiskMinFreeGb() {
        return normalizer.resolveDiskMinFreeGb(
                repository.findById(SettingsService.DISK_MIN_FREE_GB_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public int getWorkspaceRetentionDaysTerminal() {
        return normalizer.resolveWorkspaceRetentionDaysTerminal(
                repository.findById(SettingsService.WORKSPACE_RETENTION_DAYS_TERMINAL_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public int getWorkspaceRetentionDaysActive() {
        return normalizer.resolveWorkspaceRetentionDaysActive(
                repository.findById(SettingsService.WORKSPACE_RETENTION_DAYS_ACTIVE_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    @Override
    public int getServerMetricIntervalSeconds() {
        return normalizer.resolveServerMetricIntervalSeconds(
                repository.findById(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    @Override
    public int getServerMetricRetentionDays() {
        return normalizer.resolveServerMetricRetentionDays(
                repository.findById(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public AcpCapacityLimits getAcpCapacityLimits() {
        Map<String, SystemSetting> all = loadAll();
        return AcpCapacityLimits.from(all);
    }

    public SystemSetting updateBenchmarkMaxSessions(int value, String actorId) {
        return upsert(SettingsService.BENCHMARK_MAX_SESSIONS_KEY,
                String.valueOf(normalizer.normalizeBenchmarkMaxSessions(value)), actorId);
    }

    public int getAssistantMaxSessions() {
        return repository.findById(SettingsService.ASSISTANT_MAX_SESSIONS_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(Integer::parseInt)
                .orElse(DEFAULT_ASSISTANT_MAX_SESSIONS);
    }

    public Optional<SystemSetting> getAssistantMaxSessionsSetting() {
        return repository.findById(SettingsService.ASSISTANT_MAX_SESSIONS_KEY);
    }

    public int getAssistantTurnTimeoutSeconds() {
        return repository.findById(SettingsService.ASSISTANT_TURN_TIMEOUT_SECONDS_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(Integer::parseInt)
                .orElse(DEFAULT_ASSISTANT_TURN_TIMEOUT_SECONDS);
    }

    public int getAssistantCharsPerToken() {
        return repository.findById(SettingsService.ASSISTANT_CHARS_PER_TOKEN_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(Integer::parseInt)
                .orElse(DEFAULT_ASSISTANT_CHARS_PER_TOKEN);
    }

    public Optional<SystemSetting> getAssistantCharsPerTokenSetting() {
        return repository.findById(SettingsService.ASSISTANT_CHARS_PER_TOKEN_KEY);
    }

    public int getAssistantStalenessMarginTokens() {
        return repository.findById(SettingsService.ASSISTANT_STALENESS_MARGIN_TOKENS_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(Integer::parseInt)
                .orElse(DEFAULT_ASSISTANT_STALENESS_MARGIN_TOKENS);
    }

    public Optional<SystemSetting> getAssistantStalenessMarginTokensSetting() {
        return repository.findById(SettingsService.ASSISTANT_STALENESS_MARGIN_TOKENS_KEY);
    }

    public boolean isAllowParallelRuns() {
        return repository.findById(SettingsService.ALLOW_PARALLEL_RUNS_KEY)
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(DEFAULT_ALLOW_PARALLEL_RUNS);
    }

    public Optional<SystemSetting> getAllowParallelRunsSetting() {
        return repository.findById(SettingsService.ALLOW_PARALLEL_RUNS_KEY);
    }

    public String getPromptLanguage() {
        return repository.findById(SettingsService.PROMPT_LANGUAGE_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(normalizer::normalizePromptLanguage)
                .orElse(DEFAULT_PROMPT_LANGUAGE);
    }

    public String getDefaultCodingModel() {
        return repository.findById(SettingsService.DEFAULT_CODING_MODEL_KEY)
                .map(SystemSetting::getSettingValue)
                .map(normalizer::normalizeDefaultCodingModel)
                .orElse(null);
    }

    public Optional<SystemSetting> getPromptLanguageSetting() {
        return repository.findById(SettingsService.PROMPT_LANGUAGE_KEY);
    }

    /** Пин судейского флоу «canonical@version»; null/пусто = судья не настроен. */
    public String getBenchJudgeFlow() {
        return repository.findById(SettingsService.BENCH_JUDGE_FLOW_KEY)
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .orElse(null);
    }

    public SystemSetting updateBenchJudgeFlow(String benchJudgeFlow, String actorId) {
        String normalized = benchJudgeFlow == null ? "" : benchJudgeFlow.trim();
        return upsert(SettingsService.BENCH_JUDGE_FLOW_KEY, normalized, actorId);
    }

    public boolean isAgentLoginShellEnabled() {
        return repository.findById(SettingsService.AGENT_LOGIN_SHELL_ENABLED_KEY)
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(DEFAULT_AGENT_LOGIN_SHELL_ENABLED);
    }

    public Optional<SystemSetting> getAgentLoginShellEnabledSetting() {
        return repository.findById(SettingsService.AGENT_LOGIN_SHELL_ENABLED_KEY);
    }

    public String getCatalogRepoUrl() {
        return repository.findById(SettingsService.CATALOG_REPO_URL_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .orElse(DEFAULT_CATALOG_REPO_URL);
    }

    public Optional<SystemSetting> getCatalogRepoUrlSetting() {
        return repository.findById(SettingsService.CATALOG_REPO_URL_KEY);
    }

    public String getCatalogDefaultBranch() {
        return repository.findById(SettingsService.CATALOG_DEFAULT_BRANCH_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .orElse(DEFAULT_CATALOG_DEFAULT_BRANCH);
    }

    public Optional<SystemSetting> getCatalogDefaultBranchSetting() {
        return repository.findById(SettingsService.CATALOG_DEFAULT_BRANCH_KEY);
    }

    public boolean isCatalogVerifyChecksum() {
        return repository.findById(SettingsService.CATALOG_VERIFY_CHECKSUM_KEY)
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(DEFAULT_CATALOG_VERIFY_CHECKSUM);
    }

    public Optional<SystemSetting> getCatalogVerifyChecksumSetting() {
        return repository.findById(SettingsService.CATALOG_VERIFY_CHECKSUM_KEY);
    }

    public String getCatalogPublishMode() {
        return repository.findById(SettingsService.CATALOG_PUBLISH_MODE_KEY)
                .map(SystemSetting::getSettingValue)
                .map(normalizer::normalizePublishMode)
                .orElse("pr");
    }

    public Optional<SystemSetting> getCatalogPublishModeSetting() {
        return repository.findById(SettingsService.CATALOG_PUBLISH_MODE_KEY);
    }

    public String getLocalGitIdentityName() {
        return resolveSettingValue(
                repository.findById(SettingsService.GIT_LOCAL_IDENTITY_NAME_KEY),
                SettingsService.DEFAULT_LOCAL_GIT_USERNAME
        );
    }

    public String getLocalGitIdentityEmail() {
        return resolveSettingValue(
                repository.findById(SettingsService.GIT_LOCAL_IDENTITY_EMAIL_KEY),
                SettingsService.DEFAULT_LOCAL_GIT_EMAIL
        );
    }

    public SystemSetting updateWorkspaceRoot(String workspaceRoot, String actorId) {
        return upsert(
                SettingsService.WORKSPACE_ROOT_KEY,
                normalizer.normalizeWorkspaceRoot(workspaceRoot),
                actorId
        );
    }

    public SystemSetting updateRuntimeCodingAgent(String codingAgent, String actorId) {
        return upsert(
                SettingsService.CODING_AGENT_KEY,
                normalizer.normalizeCodingAgent(codingAgent),
                actorId
        );
    }

    public SystemSetting updateAiTimeoutSeconds(int aiTimeoutSeconds, String actorId) {
        validateAiTimeoutSeconds(aiTimeoutSeconds);
        return upsert(SettingsService.AI_TIMEOUT_SECONDS_KEY, String.valueOf(aiTimeoutSeconds), actorId);
    }

    public SystemSetting updateAcpIdleTimeoutSeconds(int idleTimeoutSeconds, String actorId) {
        int normalized = normalizer.normalizeAcpIdleTimeoutSeconds(idleTimeoutSeconds);
        return upsert(SettingsService.ACP_IDLE_TIMEOUT_SECONDS_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateAcpGateIdleTimeoutSeconds(int idleTimeoutSeconds, String actorId) {
        int normalized = normalizer.normalizeAcpGateIdleTimeoutSeconds(idleTimeoutSeconds);
        return upsert(SettingsService.ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateAcpMaxLiveProcesses(int maxLiveProcesses, String actorId) {
        int normalized = normalizer.normalizeAcpMaxLiveProcesses(maxLiveProcesses);
        return upsert(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateDiskMinFreeGb(int diskMinFreeGb, String actorId) {
        int normalized = normalizer.normalizeDiskMinFreeGb(diskMinFreeGb);
        return upsert(SettingsService.DISK_MIN_FREE_GB_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateWorkspaceRetentionDaysTerminal(int retentionDays, String actorId) {
        int normalized = normalizer.normalizeWorkspaceRetentionDaysTerminal(retentionDays);
        return upsert(SettingsService.WORKSPACE_RETENTION_DAYS_TERMINAL_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateWorkspaceRetentionDaysActive(int retentionDays, String actorId) {
        int normalized = normalizer.normalizeWorkspaceRetentionDaysActive(retentionDays);
        return upsert(SettingsService.WORKSPACE_RETENTION_DAYS_ACTIVE_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateServerMetricIntervalSeconds(int intervalSeconds, String actorId) {
        int normalized = normalizer.normalizeServerMetricIntervalSeconds(intervalSeconds);
        return upsert(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateServerMetricRetentionDays(int retentionDays, String actorId) {
        int normalized = normalizer.normalizeServerMetricRetentionDays(retentionDays);
        return upsert(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY, String.valueOf(normalized), actorId);
    }

    public String getWorkspaceCleanupCron() {
        return normalizer.resolveWorkspaceCleanupCron(
                repository.findById(SettingsService.WORKSPACE_CLEANUP_CRON_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public SystemSetting updateWorkspaceCleanupCron(String cron, String actorId) {
        String normalized = normalizer.normalizeWorkspaceCleanupCron(cron);
        return upsert(SettingsService.WORKSPACE_CLEANUP_CRON_KEY, normalized, actorId);
    }

    public SystemSetting updateAssistantMaxSessions(int maxSessions, String actorId) {
        int normalized = normalizer.normalizeAssistantMaxSessions(maxSessions);
        return upsert(SettingsService.ASSISTANT_MAX_SESSIONS_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateAssistantCharsPerToken(int charsPerToken, String actorId) {
        int normalized = normalizer.normalizeAssistantCharsPerToken(charsPerToken);
        return upsert(SettingsService.ASSISTANT_CHARS_PER_TOKEN_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateAssistantStalenessMarginTokens(int stalenessMarginTokens, String actorId) {
        int normalized = normalizer.normalizeAssistantStalenessMarginTokens(stalenessMarginTokens);
        return upsert(SettingsService.ASSISTANT_STALENESS_MARGIN_TOKENS_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateAssistantTurnTimeoutSeconds(int turnTimeoutSeconds, String actorId) {
        int normalized = normalizer.normalizeAssistantTurnTimeoutSeconds(turnTimeoutSeconds);
        return upsert(SettingsService.ASSISTANT_TURN_TIMEOUT_SECONDS_KEY, String.valueOf(normalized), actorId);
    }

    public SystemSetting updateAllowParallelRuns(boolean allowParallelRuns, String actorId) {
        return upsert(SettingsService.ALLOW_PARALLEL_RUNS_KEY, Boolean.toString(allowParallelRuns), actorId);
    }

    public SystemSetting updatePromptLanguage(String language, String actorId) {
        return upsert(SettingsService.PROMPT_LANGUAGE_KEY, normalizer.normalizePromptLanguage(language), actorId);
    }

    public SystemSetting updateDefaultCodingModel(String defaultCodingModel, String actorId) {
        return upsert(
                SettingsService.DEFAULT_CODING_MODEL_KEY,
                normalizer.normalizeDefaultCodingModel(defaultCodingModel),
                actorId
        );
    }

    public SystemSetting updateAgentLoginShellEnabled(boolean enabled, String actorId) {
        return upsert(SettingsService.AGENT_LOGIN_SHELL_ENABLED_KEY, Boolean.toString(enabled), actorId);
    }

    public SystemSetting updateRuntimeAgentLaunchCommand(String codingAgent, String launchCommand, String actorId) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String normalizedCommand = normalizer.normalizeAgentLaunchCommand(launchCommand);
        return upsert(agentTemplateLoader.agentLaunchCommandKey(normalizedAgent), normalizedCommand, actorId);
    }

    public SystemSetting updateRuntimeAgentSettingsJsonEnabled(String codingAgent, boolean enabled, String actorId) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return upsert(agentTemplateLoader.agentSettingsJsonEnabledKey(normalizedAgent), Boolean.toString(enabled), actorId);
    }

    public SystemSetting updateRuntimeAgentSettingsJson(String codingAgent, String settingsJson, String actorId) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String normalizedValue = normalizer.normalizeAgentSettingsJson(settingsJson);
        return upsert(agentTemplateLoader.agentSettingsJsonKey(normalizedAgent), normalizedValue, actorId);
    }

    public SystemSetting upsert(String key, String value, String actorId) {
        String normalizedValue = value == null ? "" : value;
        SystemSetting setting = repository.findById(key).orElse(null);
        // частичный PUT с null=keep резолвит и перезаписывает все ключи разом —
        // не трогаем updated_at/by настроек, чьё значение не изменилось
        if (setting != null && normalizedValue.equals(setting.getSettingValue())) {
            return setting;
        }
        if (setting == null) {
            setting = SystemSetting.builder().settingKey(key).build();
        }
        setting.setSettingValue(normalizedValue);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    /** Serializes settings writes with catalog publication admission until their transaction commits. */
    public SystemSetting lockExecutionRevision() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            return null;
        }
        return repository.lockById(SETTINGS_REVISION_KEY)
                .orElseThrow(() -> new IllegalStateException("Execution settings revision is unavailable"));
    }

    void advanceExecutionRevision(SystemSetting revision, String actorId) {
        if (revision == null) {
            return;
        }
        long next = Math.incrementExact(ExecutionSettingsRevisions.parse(revision));
        revision.setSettingValue(Long.toString(next));
        revision.setUpdatedAt(Instant.now());
        revision.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        repository.save(revision);
        eventPublisher.publishEvent(new ExecutionSettingsChangedEvent());
    }

    public Map<String, SystemSetting> loadAll() {
        return repository.findAll().stream()
                .filter(setting -> !setting.getSettingKey().startsWith("_internal."))
                .collect(Collectors.toMap(SystemSetting::getSettingKey, s -> s));
    }

    public SystemSetting latestOf(SystemSetting... settings) {
        SystemSetting latest = null;
        for (SystemSetting setting : settings) {
            if (setting == null || setting.getUpdatedAt() == null) {
                continue;
            }
            if (latest == null || setting.getUpdatedAt().isAfter(latest.getUpdatedAt())) {
                latest = setting;
            }
        }
        return latest;
    }

    public SystemSetting latestOf(Collection<SystemSetting> settings) {
        SystemSetting latest = null;
        for (SystemSetting setting : settings) {
            if (setting == null || setting.getUpdatedAt() == null) {
                continue;
            }
            if (latest == null || setting.getUpdatedAt().isAfter(latest.getUpdatedAt())) {
                latest = setting;
            }
        }
        return latest;
    }

    public String resolveSettingValue(Optional<SystemSetting> setting, String defaultValue) {
        return setting
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .orElse(defaultValue);
    }

    public void validateAiTimeoutSeconds(int aiTimeoutSeconds) {
        if (aiTimeoutSeconds < 10) {
            throw new ValidationException("ai_timeout_seconds must be at least 10");
        }
        if (aiTimeoutSeconds > 14400) {
            throw new ValidationException("ai_timeout_seconds must not exceed 14400");
        }
    }

}
