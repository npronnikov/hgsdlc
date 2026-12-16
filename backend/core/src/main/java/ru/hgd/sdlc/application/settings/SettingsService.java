package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.assistant.port.out.AssistantSessionSettings;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.settings.command.UpdateCatalogSettingsCommand;
import ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand;
import ru.hgd.sdlc.application.settings.port.in.SettingsCommandUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.port.out.GateConversationTimeoutSettings;
import ru.hgd.sdlc.application.settings.query.GetRuntimeAgentCommandQuery;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.settings.query.ListPublishModesQuery;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.application.settings.port.out.CatalogSourceSettings;
import ru.hgd.sdlc.application.settings.port.out.GateAskSettings;
import ru.hgd.sdlc.application.settings.port.out.PromptLanguageSettings;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SettingsService implements SettingsQueryUseCase, SettingsCommandUseCase, WorkspaceRootProvider,
        GateConversationTimeoutSettings, AcpProcessSettings, RunGitIdentitySettings, PromptLanguageSettings, GateAskSettings,
        AiNodeExecutionSettings, CatalogSourceSettings, AssistantSessionSettings {

    public static final String WORKSPACE_ROOT_KEY = WorkerExecutionSettings.WORKSPACE_ROOT_KEY;
    public static final String CODING_AGENT_KEY = AgentWorkspaceSettings.CODING_AGENT_KEY;
    public static final String DEFAULT_CODING_MODEL_KEY = WorkerExecutionSettings.DEFAULT_CODING_MODEL_KEY;
    public static final String AGENT_LAUNCH_COMMAND_KEY_PREFIX = AgentTemplateLoader.AGENT_LAUNCH_COMMAND_KEY_PREFIX;
    public static final String AGENT_SETTINGS_JSON_KEY_PREFIX = AgentTemplateLoader.AGENT_SETTINGS_JSON_KEY_PREFIX;
    public static final String AGENT_SETTINGS_JSON_ENABLED_KEY_PREFIX = AgentTemplateLoader.AGENT_SETTINGS_JSON_ENABLED_KEY_PREFIX;
    public static final String AGENT_LOGIN_SHELL_ENABLED_KEY = "runtime.agent_login_shell_enabled";
    public static final String AI_TIMEOUT_SECONDS_KEY = WorkerExecutionSettings.AI_TIMEOUT_SECONDS_KEY;
    public static final String ACP_IDLE_TIMEOUT_SECONDS_KEY = "runtime.acp_idle_timeout_seconds";
    public static final String ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY = "runtime.acp_gate_idle_timeout_seconds";
    public static final String ACP_MAX_LIVE_PROCESSES_KEY = AcpCapacityLimits.ACP_MAX_LIVE_PROCESSES_KEY;
    public static final String BENCHMARK_MAX_SESSIONS_KEY = AcpCapacityLimits.BENCHMARK_MAX_SESSIONS_KEY;
    public static final String ASSISTANT_MAX_SESSIONS_KEY = AcpCapacityLimits.ASSISTANT_MAX_SESSIONS_KEY;
    public static final String ASSISTANT_TURN_TIMEOUT_SECONDS_KEY = "runtime.assistant_turn_timeout_seconds";
    public static final String ASSISTANT_CHARS_PER_TOKEN_KEY = "runtime.assistant_chars_per_token";
    public static final String ASSISTANT_STALENESS_MARGIN_TOKENS_KEY = "runtime.assistant_staleness_margin_tokens";
    public static final String DISK_MIN_FREE_GB_KEY = WorkspaceRetentionSettings.DISK_MIN_FREE_GB_KEY;
    public static final String WORKSPACE_RETENTION_DAYS_TERMINAL_KEY = WorkspaceRetentionSettings.WORKSPACE_RETENTION_DAYS_TERMINAL_KEY;
    public static final String WORKSPACE_RETENTION_DAYS_ACTIVE_KEY = WorkspaceRetentionSettings.WORKSPACE_RETENTION_DAYS_ACTIVE_KEY;
    public static final String WORKSPACE_CLEANUP_CRON_KEY = WorkspaceRetentionSettings.WORKSPACE_CLEANUP_CRON_KEY;
    public static final String SERVER_METRIC_INTERVAL_SECONDS_KEY = "runtime.server_metric_interval_seconds";
    public static final String SERVER_METRIC_RETENTION_DAYS_KEY = "runtime.server_metric_retention_days";
    public static final String ALLOW_PARALLEL_RUNS_KEY = RunParallelismSetting.KEY;
    public static final String PROMPT_LANGUAGE_KEY = WorkerExecutionSettings.PROMPT_LANGUAGE_KEY;
    public static final String BENCH_JUDGE_FLOW_KEY = "bench.judge.flow";
    public static final String CATALOG_REPO_URL_KEY = WorkerExecutionSettings.CATALOG_REPO_URL_KEY;
    public static final String CATALOG_DEFAULT_BRANCH_KEY = "catalog.default_branch";
    public static final String CATALOG_VERIFY_CHECKSUM_KEY = "catalog.verify_checksum";
    public static final String CATALOG_PUBLISH_MODE_KEY = "catalog.publish_mode";
    public static final String CATALOG_GIT_SSH_PRIVATE_KEY = "catalog.git.ssh_private_key";
    public static final String CATALOG_GIT_SSH_PUBLIC_KEY = "catalog.git.ssh_public_key";
    public static final String CATALOG_GIT_SSH_PASSPHRASE = "catalog.git.ssh_passphrase";
    public static final String CATALOG_GIT_CERTIFICATE = "catalog.git.certificate";
    public static final String CATALOG_GIT_CERTIFICATE_KEY = "catalog.git.certificate_key";
    public static final String CATALOG_SCM_PROVIDER_ID_KEY = ScmProviderConfigService.CATALOG_SCM_PROVIDER_ID_KEY;
    public static final String GIT_LOCAL_IDENTITY_NAME_KEY = RunGitIdentitySettings.USERNAME_KEY;
    public static final String GIT_LOCAL_IDENTITY_EMAIL_KEY = RunGitIdentitySettings.EMAIL_KEY;

    public static final String DEFAULT_LOCAL_GIT_USERNAME = SettingsNormalizer.DEFAULT_LOCAL_GIT_USERNAME;
    public static final String DEFAULT_LOCAL_GIT_EMAIL = SettingsNormalizer.DEFAULT_LOCAL_GIT_EMAIL;

    private final SystemSettingStore systemSettingStore;
    private final RuntimeSettingsAssembler runtimeSettingsAssembler;
    private final PublishModeAvailabilityService publishModeAvailabilityService;

    @Override
    public RuntimeSettings getRuntimeSettings(GetRuntimeSettingsQuery query) {
        return runtimeSettingsAssembler.getRuntimeSettings();
    }

    @Override
    public AgentCommandResult getRuntimeAgentCommand(GetRuntimeAgentCommandQuery query) {
        String codingAgent = query == null ? null : query.codingAgent();
        return runtimeSettingsAssembler.getRuntimeAgentCommand(codingAgent);
    }

    @Override
    public List<PublishModeOption> listAvailablePublishModes(ListPublishModesQuery query) {
        return publishModeAvailabilityService.list(
                query == null ? null : query.context(),
                query == null ? null : query.projectId()
        );
    }

    @Override
    public RuntimeSettings updateRuntimeSettings(UpdateRuntimeSettingsCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        return runtimeSettingsAssembler.updateRuntimeSettings(
                command.workspaceRoot(),
                command.codingAgent(),
                command.defaultCodingModel(),
                command.aiTimeoutSeconds(),
                command.acpIdleTimeoutSeconds(),
                command.acpGateIdleTimeoutSeconds(),
                command.acpMaxLiveProcesses(),
                command.assistantMaxSessions(),
                command.benchmarkMaxSessions(),
                command.assistantCharsPerToken(),
                command.assistantStalenessMarginTokens(),
                command.assistantTurnTimeoutSeconds(),
                command.diskMinFreeGb(),
                command.workspaceRetentionDaysTerminal(),
                command.workspaceRetentionDaysActive(),
                command.workspaceCleanupCron(),
                command.serverMetricIntervalSeconds(),
                command.serverMetricRetentionDays(),
                command.allowParallelRuns(),
                command.promptLanguage(),
                command.agentLaunchCommand(),
                command.agentSettingsJson(),
                command.agentSettingsJsonEnabled(),
                command.agentLoginShellEnabled(),
                command.benchJudgeFlow(),
                command.actorId()
        );
    }

    @Override
    public RuntimeSettings updateCatalogSettings(UpdateCatalogSettingsCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        return runtimeSettingsAssembler.updateCatalogSettings(
                command.catalogRepoUrl(),
                command.catalogDefaultBranch(),
                command.catalogVerifyChecksum(),
                command.publishMode(),
                command.gitSshPrivateKey(),
                command.gitSshPublicKey(),
                command.gitSshPassphrase(),
                command.gitCertificate(),
                command.gitCertificateKey(),
                command.catalogScmProviderId(),
                command.localGitUsername(),
                command.localGitEmail(),
                command.actorId()
        );
    }

    public RuntimeSettings getRuntimeSettings() {
        return runtimeSettingsAssembler.getRuntimeSettings();
    }

    @Override
    public RunGitIdentitySettings.Identity runtimeGitIdentity() {
        var runtime = getRuntimeSettings();
        return new RunGitIdentitySettings.Identity(runtime.localGitUsername(), runtime.localGitEmail());
    }

    @Override
    public String getWorkspaceRoot() {
        return systemSettingStore.getWorkspaceRoot();
    }

    public Optional<SystemSetting> getWorkspaceRootSetting() {
        return systemSettingStore.getWorkspaceRootSetting();
    }

    public String getRuntimeCodingAgent() {
        return systemSettingStore.getRuntimeCodingAgent();
    }

    public Optional<SystemSetting> getRuntimeCodingAgentSetting() {
        return systemSettingStore.getRuntimeCodingAgentSetting();
    }

    @Override
    public String getRuntimeAgentLaunchCommand(String codingAgent) {
        return systemSettingStore.getRuntimeAgentLaunchCommand(codingAgent);
    }

    public Optional<SystemSetting> getRuntimeAgentLaunchCommandSetting(String codingAgent) {
        return systemSettingStore.getRuntimeAgentLaunchCommandSetting(codingAgent);
    }

    public boolean isRuntimeAgentSettingsJsonEnabled(String codingAgent) {
        return systemSettingStore.isRuntimeAgentSettingsJsonEnabled(codingAgent);
    }

    public Optional<SystemSetting> getRuntimeAgentSettingsJsonEnabledSetting(String codingAgent) {
        return systemSettingStore.getRuntimeAgentSettingsJsonEnabledSetting(codingAgent);
    }

    public String getRuntimeAgentSettingsJsonTemplate(String codingAgent) {
        return systemSettingStore.getRuntimeAgentSettingsJsonTemplate(codingAgent);
    }

    public String getRuntimeAgentSettingsJson(String codingAgent) {
        return systemSettingStore.getRuntimeAgentSettingsJson(codingAgent);
    }

    public Optional<SystemSetting> getRuntimeAgentSettingsJsonSetting(String codingAgent) {
        return systemSettingStore.getRuntimeAgentSettingsJsonSetting(codingAgent);
    }

    public boolean isAgentLoginShellEnabled() {
        return systemSettingStore.isAgentLoginShellEnabled();
    }

    public Optional<SystemSetting> getAgentLoginShellEnabledSetting() {
        return systemSettingStore.getAgentLoginShellEnabledSetting();
    }

    @Override
    public int getAiTimeoutSeconds() {
        return systemSettingStore.getAiTimeoutSeconds();
    }

    public Optional<SystemSetting> getAiTimeoutSecondsSetting() {
        return systemSettingStore.getAiTimeoutSecondsSetting();
    }

    public int getAcpIdleTimeoutSeconds() {
        return systemSettingStore.getAcpIdleTimeoutSeconds();
    }

    public Optional<SystemSetting> getAcpIdleTimeoutSecondsSetting() {
        return systemSettingStore.getAcpIdleTimeoutSecondsSetting();
    }

    public int getAcpGateIdleTimeoutSeconds() {
        return systemSettingStore.getAcpGateIdleTimeoutSeconds();
    }

    public Optional<SystemSetting> getAcpGateIdleTimeoutSecondsSetting() {
        return systemSettingStore.getAcpGateIdleTimeoutSecondsSetting();
    }

    public int getAcpMaxLiveProcesses() {
        return systemSettingStore.getAcpMaxLiveProcesses();
    }

    public Optional<SystemSetting> getAcpMaxLiveProcessesSetting() {
        return systemSettingStore.getAcpMaxLiveProcessesSetting();
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    @Override
    public AcpCapacityLimits getAcpCapacityLimits() {
        return systemSettingStore.getAcpCapacityLimits();
    }

    public int getBenchmarkMaxSessions() {
        return getAcpCapacityLimits().benchmark();
    }

    public int getAssistantMaxSessions() {
        return systemSettingStore.getAssistantMaxSessions();
    }

    public Optional<SystemSetting> getAssistantMaxSessionsSetting() {
        return systemSettingStore.getAssistantMaxSessionsSetting();
    }

    @Override
    public int getAssistantTurnTimeoutSeconds() {
        return systemSettingStore.getAssistantTurnTimeoutSeconds();
    }

    public int getAssistantCharsPerToken() {
        return systemSettingStore.getAssistantCharsPerToken();
    }

    public Optional<SystemSetting> getAssistantCharsPerTokenSetting() {
        return systemSettingStore.getAssistantCharsPerTokenSetting();
    }

    public int getAssistantStalenessMarginTokens() {
        return systemSettingStore.getAssistantStalenessMarginTokens();
    }

    public Optional<SystemSetting> getAssistantStalenessMarginTokensSetting() {
        return systemSettingStore.getAssistantStalenessMarginTokensSetting();
    }

    public boolean isAllowParallelRuns() {
        return systemSettingStore.isAllowParallelRuns();
    }

    public Optional<SystemSetting> getAllowParallelRunsSetting() {
        return systemSettingStore.getAllowParallelRunsSetting();
    }

    @Override
    public String getPromptLanguage() {
        return systemSettingStore.getPromptLanguage();
    }

    @Override
    public String getCatalogRepoUrl() {
        return systemSettingStore.getCatalogRepoUrl();
    }

    public String getCatalogDefaultBranch() {
        return systemSettingStore.getCatalogDefaultBranch();
    }

    public boolean isCatalogVerifyChecksum() {
        return systemSettingStore.isCatalogVerifyChecksum();
    }

    public SystemSetting updateWorkspaceRoot(String workspaceRoot, String actorId) {
        return systemSettingStore.updateWorkspaceRoot(workspaceRoot, actorId);
    }

    public SystemSetting updateRuntimeCodingAgent(String codingAgent, String actorId) {
        return systemSettingStore.updateRuntimeCodingAgent(codingAgent, actorId);
    }

    public SystemSetting updateAiTimeoutSeconds(int aiTimeoutSeconds, String actorId) {
        return systemSettingStore.updateAiTimeoutSeconds(aiTimeoutSeconds, actorId);
    }

    public SystemSetting updateAllowParallelRuns(boolean allowParallelRuns, String actorId) {
        return systemSettingStore.updateAllowParallelRuns(allowParallelRuns, actorId);
    }

    public SystemSetting updatePromptLanguage(String language, String actorId) {
        return systemSettingStore.updatePromptLanguage(language, actorId);
    }

    public SystemSetting updateRuntimeAgentLaunchCommand(String codingAgent, String launchCommand, String actorId) {
        return systemSettingStore.updateRuntimeAgentLaunchCommand(codingAgent, launchCommand, actorId);
    }

    public SystemSetting updateRuntimeAgentSettingsJsonEnabled(String codingAgent, boolean enabled, String actorId) {
        return systemSettingStore.updateRuntimeAgentSettingsJsonEnabled(codingAgent, enabled, actorId);
    }

    public SystemSetting updateRuntimeAgentSettingsJson(String codingAgent, String settingsJson, String actorId) {
        return systemSettingStore.updateRuntimeAgentSettingsJson(codingAgent, settingsJson, actorId);
    }

    public SystemSetting updateAgentLoginShellEnabled(boolean enabled, String actorId) {
        return systemSettingStore.updateAgentLoginShellEnabled(enabled, actorId);
    }

    public RuntimeSettings updateRuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            String defaultCodingModel,
            int aiTimeoutSeconds,
            Boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentSettingsJson,
            Boolean agentSettingsJsonEnabled,
            String actorId
    ) {
        return updateRuntimeSettings(
                workspaceRoot,
                codingAgent,
                defaultCodingModel,
                aiTimeoutSeconds,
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
                null,
                actorId
        );
    }

    public RuntimeSettings updateRuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            String defaultCodingModel,
            int aiTimeoutSeconds,
            Boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentSettingsJson,
            Boolean agentSettingsJsonEnabled,
            Boolean agentLoginShellEnabled,
            String actorId
    ) {
        return runtimeSettingsAssembler.updateRuntimeSettings(
                workspaceRoot,
                codingAgent,
                defaultCodingModel,
                aiTimeoutSeconds,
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
                actorId
        );
    }

    public RuntimeSettings updateRuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            String defaultCodingModel,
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
        return updateRuntimeSettings(
                workspaceRoot,
                codingAgent,
                defaultCodingModel,
                aiTimeoutSeconds,
                acpIdleTimeoutSeconds,
                null,
                acpMaxLiveProcesses,
                null,
                null,
                null,
                allowParallelRuns,
                promptLanguage,
                agentLaunchCommand,
                agentSettingsJson,
                agentSettingsJsonEnabled,
                agentLoginShellEnabled,
                actorId
        );
    }

    public RuntimeSettings updateRuntimeSettings(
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
        return runtimeSettingsAssembler.updateRuntimeSettings(
                workspaceRoot,
                codingAgent,
                defaultCodingModel,
                aiTimeoutSeconds,
                acpIdleTimeoutSeconds,
                acpGateIdleTimeoutSeconds,
                acpMaxLiveProcesses,
                assistantMaxSessions,
                assistantCharsPerToken,
                assistantStalenessMarginTokens,
                allowParallelRuns,
                promptLanguage,
                agentLaunchCommand,
                agentSettingsJson,
                agentSettingsJsonEnabled,
                agentLoginShellEnabled,
                actorId
        );
    }

    public RuntimeSettings updateCatalogSettings(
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
        return runtimeSettingsAssembler.updateCatalogSettings(
                catalogRepoUrl,
                catalogDefaultBranch,
                catalogVerifyChecksum,
                publishMode,
                gitSshPrivateKey,
                gitSshPublicKey,
                gitSshPassphrase,
                gitCertificate,
                gitCertificateKey,
                catalogScmProviderId,
                localGitUsername,
                localGitEmail,
                actorId
        );
    }

    public record RuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            String defaultCodingModel,
            int aiTimeoutSeconds,
            int acpIdleTimeoutSeconds,
            int acpGateIdleTimeoutSeconds,
            int acpMaxLiveProcesses,
            int assistantMaxSessions,
            int benchmarkMaxSessions,
            int assistantCharsPerToken,
            int assistantStalenessMarginTokens,
            int assistantTurnTimeoutSeconds,
            int diskMinFreeGb,
            int workspaceRetentionDaysTerminal,
            int workspaceRetentionDaysActive,
            String workspaceCleanupCron,
            int serverMetricIntervalSeconds,
            int serverMetricRetentionDays,
            boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentSettingsJson,
            String agentSettingsJsonTemplate,
            boolean agentSettingsJsonEnabled,
            boolean agentLoginShellEnabled,
            String benchJudgeFlow,
            String catalogRepoUrl,
            String catalogDefaultBranch,
            boolean catalogVerifyChecksum,
            String publishMode,
            String gitSshPrivateKey,
            String gitSshPublicKey,
            String gitSshPassphrase,
            String gitCertificate,
            String gitCertificateKey,
            UUID catalogScmProviderId,
            String localGitUsername,
            String localGitEmail,
            Instant updatedAt,
            String updatedBy
    ) {
    }

    public record PublishModeOption(
            String code,
            String label,
            boolean enabled
    ) {
    }

    public record AgentCommandResult(
            String codingAgent,
            String agentLaunchCommand,
            String agentSettingsJson,
            String agentSettingsJsonTemplate,
            boolean agentSettingsJsonEnabled
    ) {
    }
}
