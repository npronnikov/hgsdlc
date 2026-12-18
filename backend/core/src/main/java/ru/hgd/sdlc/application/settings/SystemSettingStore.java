package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;

import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
public class SystemSettingStore implements ServerMetricSettings {
    public static final String SETTINGS_REVISION_KEY = WorkerExecutionSettings.REVISION_KEY;
    public static final String EXECUTION_PROFILES_KEY = "_internal.execution_profiles";

    private static final int DEFAULT_ACP_MAX_LIVE_PROCESSES = 4;
    private static final int DEFAULT_ASSISTANT_MAX_SESSIONS = 2;
    // Cold-start turns (agent spawn + full page-context prompt, gateway without
    // prompt caching) measured ~3min; 180s cut them mid-flight (ACP_TIMEOUT).
    private static final int DEFAULT_ASSISTANT_TURN_TIMEOUT_SECONDS = 600;
    private static final int DEFAULT_ASSISTANT_CHARS_PER_TOKEN = 3;
    private static final int DEFAULT_ASSISTANT_STALENESS_MARGIN_TOKENS = 130000;
    private static final boolean DEFAULT_AGENT_LOGIN_SHELL_ENABLED = true;
    private static final String DEFAULT_CATALOG_DEFAULT_BRANCH = "";
    private static final boolean DEFAULT_CATALOG_VERIFY_CHECKSUM = true;

    private final SettingsRepository repository;
    private final SettingsNormalizer normalizer;
    private final AgentTemplateLoader agentTemplateLoader;
    private final AgentWorkspaceSettings agentWorkspaceSettings;
    private final WorkspaceRetentionSettings workspaceRetention;
    private final SettingsWriteOperations writes;

    public SystemSettingStore(SettingsRepository repository, SettingsNormalizer normalizer,
            AgentTemplateLoader agentTemplateLoader, AgentWorkspaceSettings agentWorkspaceSettings, SettingsWriteOperations writes) {
        this.repository = repository;
        this.normalizer = normalizer;
        this.agentTemplateLoader = agentTemplateLoader;
        this.agentWorkspaceSettings = agentWorkspaceSettings;
        this.writes = writes;
        this.workspaceRetention = new WorkspaceRetentionSettings(repository, normalizer);
    }

    public Optional<SystemSetting> findSetting(String key) {
        return repository.findById(key);
    }

    public Optional<Long> findExecutionRevision() {
        return findSetting(SETTINGS_REVISION_KEY).map(ExecutionSettingsRevisions::parse);
    }

    public String getWorkspaceRoot() {
        return new WorkerExecutionSettings(repository::findById).workspaceRoot();
    }

    public Optional<SystemSetting> getWorkspaceRootSetting() {
        return repository.findById(SettingsService.WORKSPACE_ROOT_KEY);
    }

    public String getRuntimeCodingAgent() {
        return agentWorkspaceSettings.getRuntimeCodingAgent();
    }

    public Optional<SystemSetting> getRuntimeCodingAgentSetting() {
        return repository.findById(SettingsService.CODING_AGENT_KEY);
    }

    public String getRuntimeAgentLaunchCommand(String codingAgent) {
        return agentWorkspaceSettings.getRuntimeAgentLaunchCommand(codingAgent);
    }

    public Optional<SystemSetting> getRuntimeAgentLaunchCommandSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentLaunchCommandKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public boolean isRuntimeAgentSettingsJsonEnabled(String codingAgent) {
        return agentWorkspaceSettings.isRuntimeAgentSettingsJsonEnabled(codingAgent);
    }

    public Optional<SystemSetting> getRuntimeAgentSettingsJsonEnabledSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentSettingsJsonEnabledKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public String getRuntimeAgentSettingsJsonTemplate(String codingAgent) {
        return agentTemplateLoader.loadTemplate(normalizer.normalizeCodingAgent(codingAgent));
    }

    public String getRuntimeAgentSettingsJson(String codingAgent) {
        return agentWorkspaceSettings.getRuntimeAgentSettingsJson(codingAgent);
    }

    public Optional<SystemSetting> getRuntimeAgentSettingsJsonSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentSettingsJsonKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public int getAiTimeoutSeconds() {
        return new WorkerExecutionSettings(repository::findById).aiTimeoutSeconds();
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
        return workspaceRetention.getDiskMinFreeGb();
    }

    public int getWorkspaceRetentionDaysTerminal() {
        return workspaceRetention.getWorkspaceRetentionDaysTerminal();
    }

    public int getWorkspaceRetentionDaysActive() {
        return workspaceRetention.getWorkspaceRetentionDaysActive();
    }

    @Override
    public Schedule readSchedule() {
        var values = repository.findAllById(List.of(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY,
                        SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY)).stream()
                .collect(Collectors.toMap(SystemSetting::getSettingKey, SystemSetting::getSettingValue));
        return new Schedule(
                normalizer.resolveServerMetricIntervalSeconds(values.get(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY)),
                normalizer.resolveServerMetricRetentionDays(values.get(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY)));
    }

    public int getServerMetricIntervalSeconds() {
        return normalizer.resolveServerMetricIntervalSeconds(
                repository.findById(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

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
        return RunParallelismSetting.isAllowed(repository);
    }

    public Optional<SystemSetting> getAllowParallelRunsSetting() {
        return repository.findById(SettingsService.ALLOW_PARALLEL_RUNS_KEY);
    }

    public String getPromptLanguage() {
        return new WorkerExecutionSettings(repository::findById).promptLanguage(normalizer);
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
        return new WorkerExecutionSettings(repository::findById).catalogRepoUrl();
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
        return writes.upsert(key, value, actorId);
    }

    public SystemSetting lockExecutionRevision() {
        return writes.lockExecutionRevision();
    }

    void advanceExecutionRevision(SystemSetting revision, String actorId) {
        writes.advanceExecutionRevision(revision, actorId);
    }

    public Map<String, SystemSetting> loadAll() {
        return repository.findAll().stream()
                .filter(setting -> !setting.getSettingKey().startsWith("_internal."))
                .collect(Collectors.toMap(SystemSetting::getSettingKey, s -> s));
    }

    /**
     * Действующие значения настроек по ключам строк хранилища: сохранённая строка, а пока её нет —
     * значение по умолчанию, с которым платформа уже работает. Первое сохранение формы создаёт
     * строки, которых не было; журнал действий сравнивает действующие значения до и после, чтобы
     * такое сохранение не выглядело сменой всех настроек сразу. Ключи — те же, что пишет сохранение
     * для незаполненных полей, и берутся из тех же чтений.
     */
    public Map<String, String> effectiveSettings() {
        Map<String, String> values = new LinkedHashMap<>();
        String agent = normalizer.normalizeCodingAgent(getRuntimeCodingAgent());
        values.put(SettingsService.WORKSPACE_ROOT_KEY, getWorkspaceRoot());
        values.put(SettingsService.CODING_AGENT_KEY, getRuntimeCodingAgent());
        values.put(SettingsService.DEFAULT_CODING_MODEL_KEY, getDefaultCodingModel());
        values.put(SettingsService.AI_TIMEOUT_SECONDS_KEY, String.valueOf(getAiTimeoutSeconds()));
        values.put(SettingsService.ACP_IDLE_TIMEOUT_SECONDS_KEY, String.valueOf(getAcpIdleTimeoutSeconds()));
        values.put(SettingsService.ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY, String.valueOf(getAcpGateIdleTimeoutSeconds()));
        values.put(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY, String.valueOf(getAcpMaxLiveProcesses()));
        values.put(SettingsService.ASSISTANT_MAX_SESSIONS_KEY, String.valueOf(getAssistantMaxSessions()));
        values.put(SettingsService.BENCHMARK_MAX_SESSIONS_KEY, String.valueOf(getAcpCapacityLimits().benchmark()));
        values.put(SettingsService.ASSISTANT_CHARS_PER_TOKEN_KEY, String.valueOf(getAssistantCharsPerToken()));
        values.put(SettingsService.ASSISTANT_STALENESS_MARGIN_TOKENS_KEY, String.valueOf(getAssistantStalenessMarginTokens()));
        values.put(SettingsService.ASSISTANT_TURN_TIMEOUT_SECONDS_KEY, String.valueOf(getAssistantTurnTimeoutSeconds()));
        values.put(SettingsService.DISK_MIN_FREE_GB_KEY, String.valueOf(getDiskMinFreeGb()));
        values.put(SettingsService.WORKSPACE_RETENTION_DAYS_TERMINAL_KEY, String.valueOf(getWorkspaceRetentionDaysTerminal()));
        values.put(SettingsService.WORKSPACE_RETENTION_DAYS_ACTIVE_KEY, String.valueOf(getWorkspaceRetentionDaysActive()));
        values.put(SettingsService.WORKSPACE_CLEANUP_CRON_KEY, workspaceRetention.getWorkspaceCleanupCron());
        values.put(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY, String.valueOf(getServerMetricIntervalSeconds()));
        values.put(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY, String.valueOf(getServerMetricRetentionDays()));
        values.put(SettingsService.ALLOW_PARALLEL_RUNS_KEY, String.valueOf(isAllowParallelRuns()));
        values.put(SettingsService.PROMPT_LANGUAGE_KEY, getPromptLanguage());
        values.put(agentTemplateLoader.agentLaunchCommandKey(agent), getRuntimeAgentLaunchCommand(agent));
        values.put(agentTemplateLoader.agentSettingsJsonEnabledKey(agent), String.valueOf(isRuntimeAgentSettingsJsonEnabled(agent)));
        values.put(agentTemplateLoader.agentSettingsJsonKey(agent), getRuntimeAgentSettingsJson(agent));
        values.put(SettingsService.AGENT_LOGIN_SHELL_ENABLED_KEY, String.valueOf(isAgentLoginShellEnabled()));
        values.put(SettingsService.BENCH_JUDGE_FLOW_KEY, getBenchJudgeFlow());
        values.put(SettingsService.CATALOG_REPO_URL_KEY, getCatalogRepoUrl());
        values.put(SettingsService.CATALOG_DEFAULT_BRANCH_KEY, getCatalogDefaultBranch());
        values.put(SettingsService.CATALOG_VERIFY_CHECKSUM_KEY, String.valueOf(isCatalogVerifyChecksum()));
        values.put(SettingsService.CATALOG_PUBLISH_MODE_KEY, getCatalogPublishMode());
        values.put(SettingsService.GIT_LOCAL_IDENTITY_NAME_KEY, getLocalGitIdentityName());
        values.put(SettingsService.GIT_LOCAL_IDENTITY_EMAIL_KEY, getLocalGitIdentityEmail());
        return values;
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
