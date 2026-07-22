package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.settings.command.UpdateCatalogSettingsCommand;
import ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand;
import ru.hgd.sdlc.application.settings.port.in.SettingsCommandUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeAgentCommandQuery;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.settings.query.ListPublishModesQuery;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class SettingsService implements SettingsQueryUseCase, SettingsCommandUseCase {

    public static final String WORKSPACE_ROOT_KEY = "runtime.workspace_root";
    public static final String CODING_AGENT_KEY = "runtime.coding_agent";
    public static final String AGENT_LAUNCH_COMMAND_KEY_PREFIX = "runtime.agent_launch_command.";
    public static final String AGENT_SETTINGS_JSON_KEY_PREFIX = "runtime.agent_settings_json.";
    public static final String AGENT_SETTINGS_JSON_ENABLED_KEY_PREFIX = "runtime.agent_settings_json_enabled.";
    public static final String AGENT_LOGIN_SHELL_ENABLED_KEY = "runtime.agent_login_shell_enabled";
    public static final String AI_TIMEOUT_SECONDS_KEY = "runtime.ai_timeout_seconds";
    public static final String ACP_IDLE_TIMEOUT_SECONDS_KEY = "runtime.acp_idle_timeout_seconds";
    public static final String ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY = "runtime.acp_gate_idle_timeout_seconds";
    public static final String ACP_MAX_LIVE_PROCESSES_KEY = "runtime.acp_max_live_processes";
    public static final String ALLOW_PARALLEL_RUNS_KEY = "runtime.allow_parallel_runs";
    public static final String PROMPT_LANGUAGE_KEY = "runtime.prompt_language";
    public static final String CATALOG_REPO_URL_KEY = "catalog.repo_url";
    public static final String CATALOG_DEFAULT_BRANCH_KEY = "catalog.default_branch";
    public static final String CATALOG_VERIFY_CHECKSUM_KEY = "catalog.verify_checksum";
    public static final String CATALOG_PUBLISH_MODE_KEY = "catalog.publish_mode";
    public static final String CATALOG_GIT_SSH_PRIVATE_KEY = "catalog.git.ssh_private_key";
    public static final String CATALOG_GIT_SSH_PUBLIC_KEY = "catalog.git.ssh_public_key";
    public static final String CATALOG_GIT_SSH_PASSPHRASE = "catalog.git.ssh_passphrase";
    public static final String CATALOG_GIT_CERTIFICATE = "catalog.git.certificate";
    public static final String CATALOG_GIT_CERTIFICATE_KEY = "catalog.git.certificate_key";
    public static final String CATALOG_GIT_USERNAME_KEY = "catalog.git.username";
    public static final String CATALOG_GIT_PASSWORD_KEY = "catalog.git.password_or_pat";
    public static final String CATALOG_SCM_PROVIDER_KEY = "catalog.scm.provider";
    public static final String CATALOG_SCM_PROVIDER_ID_KEY = "catalog.scm.provider_id";
    public static final String CATALOG_SCM_API_BASE_URL_KEY = "catalog.scm.api_base_url";
    public static final String CATALOG_SCM_API_TOKEN_KEY = "catalog.scm.api_token";
    public static final String CATALOG_LOCAL_GIT_USERNAME_KEY = "catalog.local_git.username";
    public static final String CATALOG_LOCAL_GIT_EMAIL_KEY = "catalog.local_git.email";

    public static final String DEFAULT_LOCAL_GIT_USERNAME = SettingsNormalizer.DEFAULT_LOCAL_GIT_USERNAME;
    public static final String DEFAULT_LOCAL_GIT_EMAIL = SettingsNormalizer.DEFAULT_LOCAL_GIT_EMAIL;

    private final SystemSettingStore systemSettingStore;
    private final RuntimeSettingsAssembler runtimeSettingsAssembler;

    public SettingsService(
            SystemSettingStore systemSettingStore,
            RuntimeSettingsAssembler runtimeSettingsAssembler
    ) {
        this.systemSettingStore = systemSettingStore;
        this.runtimeSettingsAssembler = runtimeSettingsAssembler;
    }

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
        return runtimeSettingsAssembler.listAvailablePublishModes(query == null ? null : query.context());
    }

    @Override
    public RuntimeSettings updateRuntimeSettings(UpdateRuntimeSettingsCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        return runtimeSettingsAssembler.updateRuntimeSettings(
                command.workspaceRoot(),
                command.codingAgent(),
                command.aiTimeoutSeconds(),
                command.acpIdleTimeoutSeconds(),
                command.acpGateIdleTimeoutSeconds(),
                command.acpMaxLiveProcesses(),
                command.allowParallelRuns(),
                command.promptLanguage(),
                command.agentLaunchCommand(),
                command.agentSettingsJson(),
                command.agentSettingsJsonEnabled(),
                command.agentLoginShellEnabled(),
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
                command.gitUsername(),
                command.gitPasswordOrPat(),
                command.catalogScmProviderId(),
                command.scmProvider(),
                command.scmApiBaseUrl(),
                command.scmApiToken(),
                command.localGitUsername(),
                command.localGitEmail(),
                command.actorId()
        );
    }

    public RuntimeSettings getRuntimeSettings() {
        return runtimeSettingsAssembler.getRuntimeSettings();
    }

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

    public boolean isAllowParallelRuns() {
        return systemSettingStore.isAllowParallelRuns();
    }

    public Optional<SystemSetting> getAllowParallelRunsSetting() {
        return systemSettingStore.getAllowParallelRunsSetting();
    }

    public String getPromptLanguage() {
        return systemSettingStore.getPromptLanguage();
    }

    public String getCatalogRepoUrl() {
        return systemSettingStore.getCatalogRepoUrl();
    }

    public String getCatalogDefaultBranch() {
        return systemSettingStore.getCatalogDefaultBranch();
    }

    public boolean isCatalogVerifyChecksum() {
        return systemSettingStore.isCatalogVerifyChecksum();
    }

    public List<PublishModeOption> listAvailablePublishModes(String contextRaw) {
        return runtimeSettingsAssembler.listAvailablePublishModes(contextRaw);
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
                aiTimeoutSeconds,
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
                aiTimeoutSeconds,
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
                aiTimeoutSeconds,
                acpIdleTimeoutSeconds,
                null,
                acpMaxLiveProcesses,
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
            int aiTimeoutSeconds,
            Integer acpIdleTimeoutSeconds,
            Integer acpGateIdleTimeoutSeconds,
            Integer acpMaxLiveProcesses,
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
                aiTimeoutSeconds,
                acpIdleTimeoutSeconds,
                acpGateIdleTimeoutSeconds,
                acpMaxLiveProcesses,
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
                gitUsername,
                gitPasswordOrPat,
                catalogScmProviderId,
                scmProvider,
                scmApiBaseUrl,
                scmApiToken,
                localGitUsername,
                localGitEmail,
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
            String gitUsername,
            String gitPasswordOrPat,
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
            String localGitUsername,
            String localGitEmail,
            String actorId
    ) {
        return updateCatalogSettings(
                catalogRepoUrl,
                catalogDefaultBranch,
                catalogVerifyChecksum,
                publishMode,
                gitSshPrivateKey,
                gitSshPublicKey,
                gitSshPassphrase,
                gitCertificate,
                gitCertificateKey,
                gitUsername,
                gitPasswordOrPat,
                null,
                scmProvider,
                scmApiBaseUrl,
                scmApiToken,
                localGitUsername,
                localGitEmail,
                actorId
        );
    }

    public record RuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            int aiTimeoutSeconds,
            int acpIdleTimeoutSeconds,
            int acpGateIdleTimeoutSeconds,
            int acpMaxLiveProcesses,
            boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentSettingsJson,
            String agentSettingsJsonTemplate,
            boolean agentSettingsJsonEnabled,
            boolean agentLoginShellEnabled,
            String catalogRepoUrl,
            String catalogDefaultBranch,
            boolean catalogVerifyChecksum,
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
            Instant updatedAt,
            String updatedBy
    ) {
        public RuntimeSettings(
                String workspaceRoot,
                String codingAgent,
                int aiTimeoutSeconds,
                int acpIdleTimeoutSeconds,
                int acpMaxLiveProcesses,
                boolean allowParallelRuns,
                String promptLanguage,
                String agentLaunchCommand,
                String agentSettingsJson,
                String agentSettingsJsonTemplate,
                boolean agentSettingsJsonEnabled,
                boolean agentLoginShellEnabled,
                String catalogRepoUrl,
                String catalogDefaultBranch,
                boolean catalogVerifyChecksum,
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
                Instant updatedAt,
                String updatedBy
        ) {
            this(
                    workspaceRoot,
                    codingAgent,
                    aiTimeoutSeconds,
                    acpIdleTimeoutSeconds,
                    180,
                    acpMaxLiveProcesses,
                    allowParallelRuns,
                    promptLanguage,
                    agentLaunchCommand,
                    agentSettingsJson,
                    agentSettingsJsonTemplate,
                    agentSettingsJsonEnabled,
                    agentLoginShellEnabled,
                    catalogRepoUrl,
                    catalogDefaultBranch,
                    catalogVerifyChecksum,
                    publishMode,
                    gitSshPrivateKey,
                    gitSshPublicKey,
                    gitSshPassphrase,
                    gitCertificate,
                    gitCertificateKey,
                    gitUsername,
                    gitPasswordOrPat,
                    null,
                    scmProvider,
                    scmApiBaseUrl,
                    scmApiToken,
                    localGitUsername,
                    localGitEmail,
                    updatedAt,
                    updatedBy
            );
        }

        public RuntimeSettings(
                String workspaceRoot,
                String codingAgent,
                int aiTimeoutSeconds,
                boolean allowParallelRuns,
                String promptLanguage,
                String agentLaunchCommand,
                String agentSettingsJson,
                String agentSettingsJsonTemplate,
                boolean agentSettingsJsonEnabled,
                boolean agentLoginShellEnabled,
                String catalogRepoUrl,
                String catalogDefaultBranch,
                boolean catalogVerifyChecksum,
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
                Instant updatedAt,
                String updatedBy
        ) {
            this(
                    workspaceRoot,
                    codingAgent,
                    aiTimeoutSeconds,
                    1800,
                    180,
                    4,
                    allowParallelRuns,
                    promptLanguage,
                    agentLaunchCommand,
                    agentSettingsJson,
                    agentSettingsJsonTemplate,
                    agentSettingsJsonEnabled,
                    agentLoginShellEnabled,
                    catalogRepoUrl,
                    catalogDefaultBranch,
                    catalogVerifyChecksum,
                    publishMode,
                    gitSshPrivateKey,
                    gitSshPublicKey,
                    gitSshPassphrase,
                    gitCertificate,
                    gitCertificateKey,
                    gitUsername,
                    gitPasswordOrPat,
                    null,
                    scmProvider,
                    scmApiBaseUrl,
                    scmApiToken,
                    localGitUsername,
                    localGitEmail,
                    updatedAt,
                    updatedBy
            );
        }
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
