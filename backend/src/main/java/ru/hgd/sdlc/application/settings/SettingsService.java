package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.command.UpdateCatalogSettingsCommand;
import ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand;
import ru.hgd.sdlc.application.settings.port.in.SettingsCommandUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.settings.query.GetRuntimeAgentCommandQuery;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.settings.query.ListPublishModesQuery;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
public class SettingsService implements SettingsQueryUseCase, SettingsCommandUseCase {

    public static final String WORKSPACE_ROOT_KEY = "runtime.workspace_root";
    public static final String CODING_AGENT_KEY = "runtime.coding_agent";
    public static final String AGENT_LAUNCH_COMMAND_KEY_PREFIX = "runtime.agent_launch_command.";
    public static final String AGENT_INIT_COMMAND_KEY_PREFIX = "runtime.agent_init_command.";
    public static final String AGENT_AUTO_INIT_WHEN_NO_RULE_KEY_PREFIX = "runtime.auto_init_when_no_rule.";
    public static final String AGENT_SETTINGS_JSON_KEY_PREFIX = "runtime.agent_settings_json.";
    public static final String AGENT_SETTINGS_JSON_ENABLED_KEY_PREFIX = "runtime.agent_settings_json_enabled.";
    public static final String AI_TIMEOUT_SECONDS_KEY = "runtime.ai_timeout_seconds";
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
    public static final String CATALOG_SCM_API_BASE_URL_KEY = "catalog.scm.api_base_url";
    public static final String CATALOG_SCM_API_TOKEN_KEY = "catalog.scm.api_token";
    public static final String CATALOG_LOCAL_GIT_USERNAME_KEY = "catalog.local_git.username";
    public static final String CATALOG_LOCAL_GIT_EMAIL_KEY = "catalog.local_git.email";
    public static final String DEFAULT_LOCAL_GIT_USERNAME = SettingsNormalizer.DEFAULT_LOCAL_GIT_USERNAME;
    public static final String DEFAULT_LOCAL_GIT_EMAIL = SettingsNormalizer.DEFAULT_LOCAL_GIT_EMAIL;
    private static final String DEFAULT_WORKSPACE_ROOT = "/tmp/workspace";
    private static final String DEFAULT_CODING_AGENT = "qwen";
    private static final int DEFAULT_AI_TIMEOUT_SECONDS = 900;
    private static final boolean DEFAULT_ALLOW_PARALLEL_RUNS = false;
    private static final String DEFAULT_PROMPT_LANGUAGE = "en";
    private static final String DEFAULT_CATALOG_REPO_URL = "";
    private static final String DEFAULT_CATALOG_DEFAULT_BRANCH = "";
    private static final boolean DEFAULT_CATALOG_VERIFY_CHECKSUM = true;
    private static final String DEFAULT_CATALOG_PUBLISH_MODE = "pr";
    private static final String DEFAULT_CATALOG_SCM_PROVIDER = "github";
    private static final String DEFAULT_CATALOG_GITHUB_API_BASE_URL = "https://api.github.com";

    private final SettingsRepository repository;
    private final SettingsNormalizer normalizer;
    private final AgentTemplateLoader agentTemplateLoader;

    public SettingsService(SettingsRepository repository,
                           SettingsNormalizer normalizer,
                           AgentTemplateLoader agentTemplateLoader) {
        this.repository = repository;
        this.normalizer = normalizer;
        this.agentTemplateLoader = agentTemplateLoader;
    }

    @Override
    public RuntimeSettings getRuntimeSettings(GetRuntimeSettingsQuery query) {
        return getRuntimeSettings();
    }

    @Override
    public AgentCommandResult getRuntimeAgentCommand(GetRuntimeAgentCommandQuery query) {
        String codingAgent = query == null ? null : query.codingAgent();
        if (codingAgent == null || codingAgent.isBlank()) {
            throw new ValidationException("coding_agent is required");
        }
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return new AgentCommandResult(
                normalizedAgent,
                getRuntimeAgentLaunchCommand(normalizedAgent),
                getRuntimeAgentInitCommand(normalizedAgent),
                isRuntimeAgentAutoInitWhenNoRule(normalizedAgent),
                getRuntimeAgentSettingsJson(normalizedAgent),
                getRuntimeAgentSettingsJsonTemplate(normalizedAgent),
                isRuntimeAgentSettingsJsonEnabled(normalizedAgent)
        );
    }

    @Override
    public List<PublishModeOption> listAvailablePublishModes(ListPublishModesQuery query) {
        return listAvailablePublishModes(query == null ? null : query.context());
    }

    @Override
    public RuntimeSettings updateRuntimeSettings(UpdateRuntimeSettingsCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        return updateRuntimeSettings(
                command.workspaceRoot(),
                command.codingAgent(),
                command.aiTimeoutSeconds(),
                command.allowParallelRuns(),
                command.promptLanguage(),
                command.agentLaunchCommand(),
                command.agentInitCommand(),
                command.autoInitWhenNoRule(),
                command.agentSettingsJson(),
                command.agentSettingsJsonEnabled(),
                command.actorId()
        );
    }

    @Override
    public RuntimeSettings updateCatalogSettings(UpdateCatalogSettingsCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        return updateCatalogSettings(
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
                command.scmProvider(),
                command.scmApiBaseUrl(),
                command.scmApiToken(),
                command.localGitUsername(),
                command.localGitEmail(),
                command.actorId()
        );
    }

    // ---- Runtime settings — getters ----

    public String getWorkspaceRoot() {
        return repository.findById(WORKSPACE_ROOT_KEY)
                .map(SystemSetting::getSettingValue)
                .filter((value) -> !value.isBlank())
                .orElse(DEFAULT_WORKSPACE_ROOT);
    }

    public Optional<SystemSetting> getWorkspaceRootSetting() {
        return repository.findById(WORKSPACE_ROOT_KEY);
    }

    public String getRuntimeCodingAgent() {
        return repository.findById(CODING_AGENT_KEY)
                .map(SystemSetting::getSettingValue)
                .filter((value) -> !value.isBlank())
                .map(normalizer::normalizeCodingAgent)
                .orElse(DEFAULT_CODING_AGENT);
    }

    public Optional<SystemSetting> getRuntimeCodingAgentSetting() {
        return repository.findById(CODING_AGENT_KEY);
    }

    public String getRuntimeAgentLaunchCommand(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String settingKey = agentTemplateLoader.agentLaunchCommandKey(normalizedAgent);
        return repository.findById(settingKey)
                .map(SystemSetting::getSettingValue)
                .filter((value) -> value != null && !value.isBlank())
                .orElseGet(() -> agentTemplateLoader.defaultAgentLaunchCommand(normalizedAgent));
    }

    public Optional<SystemSetting> getRuntimeAgentLaunchCommandSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentLaunchCommandKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public String getRuntimeAgentInitCommand(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String settingKey = agentTemplateLoader.agentInitCommandKey(normalizedAgent);
        return repository.findById(settingKey)
                .map(SystemSetting::getSettingValue)
                .filter((value) -> value != null && !value.isBlank())
                .orElseGet(() -> agentTemplateLoader.defaultAgentInitCommand(normalizedAgent));
    }

    public Optional<SystemSetting> getRuntimeAgentInitCommandSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentInitCommandKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public boolean isRuntimeAgentAutoInitWhenNoRule(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return repository.findById(agentTemplateLoader.agentAutoInitWhenNoRuleKey(normalizedAgent))
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter((value) -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(false);
    }

    public Optional<SystemSetting> getRuntimeAgentAutoInitWhenNoRuleSetting(String codingAgent) {
        return repository.findById(agentTemplateLoader.agentAutoInitWhenNoRuleKey(normalizer.normalizeCodingAgent(codingAgent)));
    }

    public boolean isRuntimeAgentSettingsJsonEnabled(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return repository.findById(agentTemplateLoader.agentSettingsJsonEnabledKey(normalizedAgent))
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter((value) -> !value.isBlank())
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
        return repository.findById(AI_TIMEOUT_SECONDS_KEY)
                .map(SystemSetting::getSettingValue)
                .filter((value) -> !value.isBlank())
                .map(Integer::parseInt)
                .orElse(DEFAULT_AI_TIMEOUT_SECONDS);
    }

    public Optional<SystemSetting> getAiTimeoutSecondsSetting() {
        return repository.findById(AI_TIMEOUT_SECONDS_KEY);
    }

    public boolean isAllowParallelRuns() {
        return repository.findById(ALLOW_PARALLEL_RUNS_KEY)
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter((value) -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(DEFAULT_ALLOW_PARALLEL_RUNS);
    }

    public Optional<SystemSetting> getAllowParallelRunsSetting() {
        return repository.findById(ALLOW_PARALLEL_RUNS_KEY);
    }

    public String getPromptLanguage() {
        return repository.findById(PROMPT_LANGUAGE_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(v -> !v.isBlank())
                .map(normalizer::normalizePromptLanguage)
                .orElse(DEFAULT_PROMPT_LANGUAGE);
    }

    public String getCatalogRepoUrl() {
        return repository.findById(CATALOG_REPO_URL_KEY)
                .map(SystemSetting::getSettingValue)
                .filter((value) -> !value.isBlank())
                .orElse(DEFAULT_CATALOG_REPO_URL);
    }

    public String getCatalogDefaultBranch() {
        return repository.findById(CATALOG_DEFAULT_BRANCH_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(v -> !v.isBlank())
                .orElse(DEFAULT_CATALOG_DEFAULT_BRANCH);
    }

    public boolean isCatalogVerifyChecksum() {
        return repository.findById(CATALOG_VERIFY_CHECKSUM_KEY)
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter((value) -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(DEFAULT_CATALOG_VERIFY_CHECKSUM);
    }

    public List<PublishModeOption> listAvailablePublishModes(String contextRaw) {
        String context = contextRaw == null ? "" : contextRaw.trim().toLowerCase(Locale.ROOT);
        boolean includeLocal = "debug".equals(context);
        boolean prAvailable = isPrPublishModeAvailable();
        List<PublishModeOption> options = new ArrayList<>();
        if (includeLocal) {
            options.add(new PublishModeOption("local", "Local (commit only)"));
        }
        options.add(new PublishModeOption("branch", includeLocal ? "Branch (push branch)" : "Branch"));
        if (prAvailable) {
            options.add(new PublishModeOption("pr", includeLocal ? "PR (push + create PR)" : "Pull Request"));
        }
        return List.copyOf(options);
    }

    // ---- Runtime settings — updates ----

    public SystemSetting updateWorkspaceRoot(String workspaceRoot, String actorId) {
        String normalized = normalizer.normalizeWorkspaceRoot(workspaceRoot);
        SystemSetting setting = repository.findById(WORKSPACE_ROOT_KEY)
                .orElseGet(() -> SystemSetting.builder().settingKey(WORKSPACE_ROOT_KEY).build());
        setting.setSettingValue(normalized);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updateRuntimeCodingAgent(String codingAgent, String actorId) {
        String normalized = normalizer.normalizeCodingAgent(codingAgent);
        SystemSetting setting = repository.findById(CODING_AGENT_KEY)
                .orElseGet(() -> SystemSetting.builder().settingKey(CODING_AGENT_KEY).build());
        setting.setSettingValue(normalized);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updateAiTimeoutSeconds(int aiTimeoutSeconds, String actorId) {
        validateAiTimeoutSeconds(aiTimeoutSeconds);
        SystemSetting setting = repository.findById(AI_TIMEOUT_SECONDS_KEY)
                .orElseGet(() -> SystemSetting.builder().settingKey(AI_TIMEOUT_SECONDS_KEY).build());
        setting.setSettingValue(String.valueOf(aiTimeoutSeconds));
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updateAllowParallelRuns(boolean allowParallelRuns, String actorId) {
        SystemSetting setting = repository.findById(ALLOW_PARALLEL_RUNS_KEY)
                .orElseGet(() -> SystemSetting.builder().settingKey(ALLOW_PARALLEL_RUNS_KEY).build());
        setting.setSettingValue(Boolean.toString(allowParallelRuns));
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updatePromptLanguage(String language, String actorId) {
        String normalized = normalizer.normalizePromptLanguage(language);
        SystemSetting setting = repository.findById(PROMPT_LANGUAGE_KEY)
                .orElseGet(() -> SystemSetting.builder().settingKey(PROMPT_LANGUAGE_KEY).build());
        setting.setSettingValue(normalized);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updateRuntimeAgentLaunchCommand(String codingAgent, String launchCommand, String actorId) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String normalizedCommand = normalizer.normalizeAgentLaunchCommand(launchCommand);
        SystemSetting setting = repository.findById(agentTemplateLoader.agentLaunchCommandKey(normalizedAgent))
                .orElseGet(() -> SystemSetting.builder().settingKey(agentTemplateLoader.agentLaunchCommandKey(normalizedAgent)).build());
        setting.setSettingValue(normalizedCommand);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updateRuntimeAgentInitCommand(String codingAgent, String initCommand, String actorId) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String normalizedCommand = normalizer.normalizeAgentInitCommand(initCommand);
        String key = agentTemplateLoader.agentInitCommandKey(normalizedAgent);
        SystemSetting setting = repository.findById(key)
                .orElseGet(() -> SystemSetting.builder().settingKey(key).build());
        setting.setSettingValue(normalizedCommand);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updateRuntimeAgentAutoInitWhenNoRule(String codingAgent, boolean enabled, String actorId) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String key = agentTemplateLoader.agentAutoInitWhenNoRuleKey(normalizedAgent);
        SystemSetting setting = repository.findById(key)
                .orElseGet(() -> SystemSetting.builder().settingKey(key).build());
        setting.setSettingValue(Boolean.toString(enabled));
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updateRuntimeAgentSettingsJsonEnabled(String codingAgent, boolean enabled, String actorId) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String key = agentTemplateLoader.agentSettingsJsonEnabledKey(normalizedAgent);
        SystemSetting setting = repository.findById(key)
                .orElseGet(() -> SystemSetting.builder().settingKey(key).build());
        setting.setSettingValue(Boolean.toString(enabled));
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    public SystemSetting updateRuntimeAgentSettingsJson(String codingAgent, String settingsJson, String actorId) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        String key = agentTemplateLoader.agentSettingsJsonKey(normalizedAgent);
        String normalizedSettingsJson = normalizer.normalizeAgentSettingsJson(settingsJson);
        SystemSetting setting = repository.findById(key)
                .orElseGet(() -> SystemSetting.builder().settingKey(key).build());
        setting.setSettingValue(normalizedSettingsJson);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    // ---- Composite settings reads/writes ----

    @Transactional
    public RuntimeSettings getRuntimeSettings() {
        Optional<SystemSetting> workspaceSetting    = getWorkspaceRootSetting();
        Optional<SystemSetting> codingAgentSetting  = getRuntimeCodingAgentSetting();
        Optional<SystemSetting> aiTimeoutSetting    = getAiTimeoutSecondsSetting();
        Optional<SystemSetting> allowParallelRunsSetting = getAllowParallelRunsSetting();
        Optional<SystemSetting> catalogRepoUrl      = repository.findById(CATALOG_REPO_URL_KEY);
        Optional<SystemSetting> catalogBranch       = repository.findById(CATALOG_DEFAULT_BRANCH_KEY);
        Optional<SystemSetting> catalogVerifyChecksum = repository.findById(CATALOG_VERIFY_CHECKSUM_KEY);
        Optional<SystemSetting> publishMode         = repository.findById(CATALOG_PUBLISH_MODE_KEY);
        Optional<SystemSetting> sshPrivate          = repository.findById(CATALOG_GIT_SSH_PRIVATE_KEY);
        Optional<SystemSetting> sshPublic           = repository.findById(CATALOG_GIT_SSH_PUBLIC_KEY);
        Optional<SystemSetting> sshPass             = repository.findById(CATALOG_GIT_SSH_PASSPHRASE);
        Optional<SystemSetting> cert                = repository.findById(CATALOG_GIT_CERTIFICATE);
        Optional<SystemSetting> certKey             = repository.findById(CATALOG_GIT_CERTIFICATE_KEY);
        Optional<SystemSetting> gitUser             = repository.findById(CATALOG_GIT_USERNAME_KEY);
        Optional<SystemSetting> scmProviderSetting  = repository.findById(CATALOG_SCM_PROVIDER_KEY);
        Optional<SystemSetting> scmApiBaseUrlSetting = repository.findById(CATALOG_SCM_API_BASE_URL_KEY);
        Optional<SystemSetting> scmApiTokenSetting  = repository.findById(CATALOG_SCM_API_TOKEN_KEY);
        Optional<SystemSetting> localGitUser        = repository.findById(CATALOG_LOCAL_GIT_USERNAME_KEY);
        Optional<SystemSetting> localGitEmail       = repository.findById(CATALOG_LOCAL_GIT_EMAIL_KEY);
        Optional<SystemSetting> promptLanguageSetting = repository.findById(PROMPT_LANGUAGE_KEY);
        String effectiveCodingAgent = codingAgentSetting.map(SystemSetting::getSettingValue)
                .filter((value) -> !value.isBlank())
                .map(normalizer::normalizeCodingAgent)
                .orElse(DEFAULT_CODING_AGENT);
        Optional<SystemSetting> agentLaunchCommandSetting = getRuntimeAgentLaunchCommandSetting(effectiveCodingAgent);
        Optional<SystemSetting> agentInitCommandSetting = getRuntimeAgentInitCommandSetting(effectiveCodingAgent);
        Optional<SystemSetting> agentAutoInitWhenNoRuleSetting = getRuntimeAgentAutoInitWhenNoRuleSetting(effectiveCodingAgent);
        Optional<SystemSetting> agentSettingsJsonSetting = getRuntimeAgentSettingsJsonSetting(effectiveCodingAgent);
        Optional<SystemSetting> agentSettingsJsonEnabledSetting = getRuntimeAgentSettingsJsonEnabledSetting(effectiveCodingAgent);
        SystemSetting latestSetting = latestOf(
                workspaceSetting.orElse(null), codingAgentSetting.orElse(null), aiTimeoutSetting.orElse(null),
                allowParallelRunsSetting.orElse(null),
                catalogRepoUrl.orElse(null), catalogBranch.orElse(null), catalogVerifyChecksum.orElse(null), publishMode.orElse(null),
                sshPrivate.orElse(null), sshPublic.orElse(null), sshPass.orElse(null),
                cert.orElse(null), certKey.orElse(null), gitUser.orElse(null),
                scmProviderSetting.orElse(null), scmApiBaseUrlSetting.orElse(null), scmApiTokenSetting.orElse(null),
                localGitUser.orElse(null), localGitEmail.orElse(null), promptLanguageSetting.orElse(null),
                agentLaunchCommandSetting.orElse(null), agentInitCommandSetting.orElse(null),
                agentAutoInitWhenNoRuleSetting.orElse(null), agentSettingsJsonSetting.orElse(null),
                agentSettingsJsonEnabledSetting.orElse(null)
        );
        String resolvedScmProvider = scmProviderSetting.map(SystemSetting::getSettingValue)
                .map(normalizer::normalizeScmProvider)
                .orElse(DEFAULT_CATALOG_SCM_PROVIDER);
        String resolvedScmApiBaseUrl = normalizer.normalizeScmApiBaseUrl(
                resolvedScmProvider,
                scmApiBaseUrlSetting.map(SystemSetting::getSettingValue).orElse(null)
        );
        String resolvedScmApiToken = normalizer.trimToEmpty(scmApiTokenSetting.map(SystemSetting::getSettingValue).orElse(null));
        return new RuntimeSettings(
                workspaceSetting.map(SystemSetting::getSettingValue).orElse(getWorkspaceRoot()),
                effectiveCodingAgent,
                aiTimeoutSetting.map(SystemSetting::getSettingValue).map(Integer::parseInt).orElse(DEFAULT_AI_TIMEOUT_SECONDS),
                allowParallelRunsSetting.map(SystemSetting::getSettingValue).map(Boolean::parseBoolean).orElse(DEFAULT_ALLOW_PARALLEL_RUNS),
                promptLanguageSetting.map(SystemSetting::getSettingValue).map(normalizer::normalizePromptLanguage).orElse(DEFAULT_PROMPT_LANGUAGE),
                getRuntimeAgentLaunchCommand(effectiveCodingAgent),
                getRuntimeAgentInitCommand(effectiveCodingAgent),
                isRuntimeAgentAutoInitWhenNoRule(effectiveCodingAgent),
                getRuntimeAgentSettingsJson(effectiveCodingAgent),
                getRuntimeAgentSettingsJsonTemplate(effectiveCodingAgent),
                isRuntimeAgentSettingsJsonEnabled(effectiveCodingAgent),
                catalogRepoUrl.map(SystemSetting::getSettingValue).filter((value) -> !value.isBlank()).orElse(DEFAULT_CATALOG_REPO_URL),
                catalogBranch.map(SystemSetting::getSettingValue).orElse(DEFAULT_CATALOG_DEFAULT_BRANCH),
                catalogVerifyChecksum.map(SystemSetting::getSettingValue).map(Boolean::parseBoolean).orElse(DEFAULT_CATALOG_VERIFY_CHECKSUM),
                publishMode.map(SystemSetting::getSettingValue).orElse(DEFAULT_CATALOG_PUBLISH_MODE),
                sshPrivate.map(SystemSetting::getSettingValue).orElse(""),
                sshPublic.map(SystemSetting::getSettingValue).orElse(""),
                sshPass.map(SystemSetting::getSettingValue).orElse(""),
                cert.map(SystemSetting::getSettingValue).orElse(""),
                certKey.map(SystemSetting::getSettingValue).orElse(""),
                gitUser.map(SystemSetting::getSettingValue).orElse(""),
                "",
                resolvedScmProvider,
                resolvedScmApiBaseUrl,
                resolvedScmApiToken,
                resolveSettingValue(localGitUser, DEFAULT_LOCAL_GIT_USERNAME),
                resolveSettingValue(localGitEmail, DEFAULT_LOCAL_GIT_EMAIL),
                latestSetting == null ? null : latestSetting.getUpdatedAt(),
                latestSetting == null ? null : latestSetting.getUpdatedBy()
        );
    }

    @Transactional
    public RuntimeSettings updateRuntimeSettings(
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
        SystemSetting workspaceSetting      = updateWorkspaceRoot(workspaceRoot, actorId);
        SystemSetting codingAgentSetting    = updateRuntimeCodingAgent(codingAgent, actorId);
        SystemSetting aiTimeoutSetting      = updateAiTimeoutSeconds(aiTimeoutSeconds, actorId);
        boolean normalizedAllowParallelRuns = allowParallelRuns != null ? allowParallelRuns : isAllowParallelRuns();
        SystemSetting allowParallelRunsSetting = updateAllowParallelRuns(normalizedAllowParallelRuns, actorId);
        SystemSetting promptLanguageSetting = updatePromptLanguage(promptLanguage, actorId);
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgentSetting.getSettingValue());
        SystemSetting agentLaunchCommandSetting = updateRuntimeAgentLaunchCommand(
                normalizedAgent,
                agentLaunchCommand,
                actorId
        );
        String normalizedAgentInitCommand = (agentInitCommand != null && !agentInitCommand.isBlank())
                ? agentInitCommand
                : getRuntimeAgentInitCommand(normalizedAgent);
        SystemSetting agentInitCommandSetting = updateRuntimeAgentInitCommand(
                normalizedAgent,
                normalizedAgentInitCommand,
                actorId
        );
        boolean normalizedAutoInitWhenNoRule = autoInitWhenNoRule != null
                ? autoInitWhenNoRule
                : isRuntimeAgentAutoInitWhenNoRule(normalizedAgent);
        SystemSetting autoInitWhenNoRuleSetting = updateRuntimeAgentAutoInitWhenNoRule(
                normalizedAgent,
                normalizedAutoInitWhenNoRule,
                actorId
        );
        String normalizedAgentSettingsJsonValue = agentSettingsJson != null
                ? normalizer.normalizeAgentSettingsJson(agentSettingsJson)
                : getRuntimeAgentSettingsJson(normalizedAgent);
        SystemSetting agentSettingsJsonSetting = updateRuntimeAgentSettingsJson(
                normalizedAgent,
                normalizedAgentSettingsJsonValue,
                actorId
        );
        boolean normalizedSettingsJsonEnabled = agentSettingsJsonEnabled != null
                ? agentSettingsJsonEnabled
                : isRuntimeAgentSettingsJsonEnabled(normalizedAgent);
        SystemSetting agentSettingsJsonEnabledSetting = updateRuntimeAgentSettingsJsonEnabled(
                normalizedAgent,
                normalizedSettingsJsonEnabled,
                actorId
        );
        SystemSetting latestSetting         = latestOf(
                workspaceSetting,
                codingAgentSetting,
                aiTimeoutSetting,
                allowParallelRunsSetting,
                promptLanguageSetting,
                agentLaunchCommandSetting,
                agentInitCommandSetting,
                autoInitWhenNoRuleSetting,
                agentSettingsJsonSetting,
                agentSettingsJsonEnabledSetting
        );
        return new RuntimeSettings(
                workspaceSetting.getSettingValue(),
                normalizedAgent,
                Integer.parseInt(aiTimeoutSetting.getSettingValue()),
                normalizedAllowParallelRuns,
                promptLanguageSetting.getSettingValue(),
                agentLaunchCommandSetting.getSettingValue(),
                agentInitCommandSetting.getSettingValue(),
                normalizedAutoInitWhenNoRule,
                agentSettingsJsonSetting.getSettingValue(),
                getRuntimeAgentSettingsJsonTemplate(normalizedAgent),
                normalizedSettingsJsonEnabled,
                repository.findById(CATALOG_REPO_URL_KEY).map(SystemSetting::getSettingValue).filter((value) -> !value.isBlank()).orElse(DEFAULT_CATALOG_REPO_URL),
                repository.findById(CATALOG_DEFAULT_BRANCH_KEY).map(SystemSetting::getSettingValue).orElse(DEFAULT_CATALOG_DEFAULT_BRANCH),
                repository.findById(CATALOG_VERIFY_CHECKSUM_KEY).map(SystemSetting::getSettingValue).map(Boolean::parseBoolean).orElse(DEFAULT_CATALOG_VERIFY_CHECKSUM),
                repository.findById(CATALOG_PUBLISH_MODE_KEY).map(SystemSetting::getSettingValue).orElse(DEFAULT_CATALOG_PUBLISH_MODE),
                repository.findById(CATALOG_GIT_SSH_PRIVATE_KEY).map(SystemSetting::getSettingValue).orElse(""),
                repository.findById(CATALOG_GIT_SSH_PUBLIC_KEY).map(SystemSetting::getSettingValue).orElse(""),
                repository.findById(CATALOG_GIT_SSH_PASSPHRASE).map(SystemSetting::getSettingValue).orElse(""),
                repository.findById(CATALOG_GIT_CERTIFICATE).map(SystemSetting::getSettingValue).orElse(""),
                repository.findById(CATALOG_GIT_CERTIFICATE_KEY).map(SystemSetting::getSettingValue).orElse(""),
                repository.findById(CATALOG_GIT_USERNAME_KEY).map(SystemSetting::getSettingValue).orElse(""),
                "",
                repository.findById(CATALOG_SCM_PROVIDER_KEY)
                        .map(SystemSetting::getSettingValue)
                        .map(normalizer::normalizeScmProvider)
                        .orElse(DEFAULT_CATALOG_SCM_PROVIDER),
                normalizer.normalizeScmApiBaseUrl(
                        repository.findById(CATALOG_SCM_PROVIDER_KEY)
                                .map(SystemSetting::getSettingValue)
                                .map(normalizer::normalizeScmProvider)
                                .orElse(DEFAULT_CATALOG_SCM_PROVIDER),
                        repository.findById(CATALOG_SCM_API_BASE_URL_KEY).map(SystemSetting::getSettingValue).orElse(null)
                ),
                normalizer.trimToEmpty(repository.findById(CATALOG_SCM_API_TOKEN_KEY).map(SystemSetting::getSettingValue).orElse("")),
                resolveSettingValue(repository.findById(CATALOG_LOCAL_GIT_USERNAME_KEY), DEFAULT_LOCAL_GIT_USERNAME),
                resolveSettingValue(repository.findById(CATALOG_LOCAL_GIT_EMAIL_KEY), DEFAULT_LOCAL_GIT_EMAIL),
                latestSetting.getUpdatedAt(),
                latestSetting.getUpdatedBy()
        );
    }

    @Transactional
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
        String effectiveCodingAgent = getRuntimeCodingAgent();
        SystemSetting repo      = upsert(CATALOG_REPO_URL_KEY, catalogRepoUrl == null ? "" : catalogRepoUrl.trim(), actorId);
        SystemSetting branch    = upsert(CATALOG_DEFAULT_BRANCH_KEY, normalizer.normalizeBranch(catalogDefaultBranch), actorId);
        SystemSetting verifyChecksum = upsert(
                CATALOG_VERIFY_CHECKSUM_KEY,
                Boolean.toString(catalogVerifyChecksum != null ? catalogVerifyChecksum : isCatalogVerifyChecksum()),
                actorId
        );
        SystemSetting mode      = upsert(CATALOG_PUBLISH_MODE_KEY, normalizer.normalizePublishMode(publishMode), actorId);
        SystemSetting sshPr     = upsert(CATALOG_GIT_SSH_PRIVATE_KEY, gitSshPrivateKey == null ? "" : gitSshPrivateKey, actorId);
        SystemSetting sshPb     = upsert(CATALOG_GIT_SSH_PUBLIC_KEY, gitSshPublicKey == null ? "" : gitSshPublicKey, actorId);
        SystemSetting sshPs     = upsert(CATALOG_GIT_SSH_PASSPHRASE, gitSshPassphrase == null ? "" : gitSshPassphrase, actorId);
        SystemSetting cert      = upsert(CATALOG_GIT_CERTIFICATE, gitCertificate == null ? "" : gitCertificate, actorId);
        SystemSetting certKey   = upsert(CATALOG_GIT_CERTIFICATE_KEY, gitCertificateKey == null ? "" : gitCertificateKey, actorId);
        SystemSetting user      = upsert(CATALOG_GIT_USERNAME_KEY, gitUsername == null ? "" : gitUsername.trim(), actorId);
        String normalizedScmApiToken = normalizer.trimToEmpty(scmApiToken);
        if (normalizedScmApiToken.isBlank()) {
            normalizedScmApiToken = normalizer.trimToEmpty(gitPasswordOrPat);
        }
        SystemSetting pass      = upsert(CATALOG_GIT_PASSWORD_KEY, "", actorId);
        String normalizedScmProvider = normalizer.normalizeScmProvider(scmProvider);
        SystemSetting scmProviderSetting = upsert(CATALOG_SCM_PROVIDER_KEY, normalizedScmProvider, actorId);
        SystemSetting scmApiBaseUrlSetting = upsert(
                CATALOG_SCM_API_BASE_URL_KEY,
                normalizer.normalizeScmApiBaseUrl(normalizedScmProvider, scmApiBaseUrl),
                actorId
        );
        SystemSetting scmApiTokenSetting = upsert(CATALOG_SCM_API_TOKEN_KEY, normalizedScmApiToken, actorId);
        SystemSetting localUser = upsert(CATALOG_LOCAL_GIT_USERNAME_KEY, normalizer.normalizeLocalGitUsername(localGitUsername), actorId);
        SystemSetting localEmail = upsert(CATALOG_LOCAL_GIT_EMAIL_KEY, normalizer.normalizeLocalGitEmail(localGitEmail), actorId);
        SystemSetting latest    = latestOf(
                repo, branch, verifyChecksum, mode, sshPr, sshPb, sshPs, cert, certKey, user, pass,
                scmProviderSetting, scmApiBaseUrlSetting, scmApiTokenSetting, localUser, localEmail
        );
        return new RuntimeSettings(
                getWorkspaceRoot(),
                effectiveCodingAgent,
                getAiTimeoutSeconds(),
                isAllowParallelRuns(),
                getPromptLanguage(),
                getRuntimeAgentLaunchCommand(effectiveCodingAgent),
                getRuntimeAgentInitCommand(effectiveCodingAgent),
                isRuntimeAgentAutoInitWhenNoRule(effectiveCodingAgent),
                getRuntimeAgentSettingsJson(effectiveCodingAgent),
                getRuntimeAgentSettingsJsonTemplate(effectiveCodingAgent),
                isRuntimeAgentSettingsJsonEnabled(effectiveCodingAgent),
                repo.getSettingValue(),
                branch.getSettingValue(),
                Boolean.parseBoolean(verifyChecksum.getSettingValue()),
                mode.getSettingValue(),
                sshPr.getSettingValue(),
                sshPb.getSettingValue(),
                sshPs.getSettingValue(),
                cert.getSettingValue(),
                certKey.getSettingValue(),
                user.getSettingValue(),
                "",
                scmProviderSetting.getSettingValue(),
                scmApiBaseUrlSetting.getSettingValue(),
                normalizer.trimToEmpty(scmApiTokenSetting.getSettingValue()),
                resolveSettingValue(Optional.of(localUser), DEFAULT_LOCAL_GIT_USERNAME),
                resolveSettingValue(Optional.of(localEmail), DEFAULT_LOCAL_GIT_EMAIL),
                latest.getUpdatedAt(),
                latest.getUpdatedBy()
        );
    }

    // ---- Helpers ----

    private SystemSetting upsert(String key, String value, String actorId) {
        SystemSetting setting = repository.findById(key).orElseGet(() -> SystemSetting.builder().settingKey(key).build());
        setting.setSettingValue(value == null ? "" : value);
        setting.setUpdatedAt(Instant.now());
        setting.setUpdatedBy(actorId == null || actorId.isBlank() ? "system" : actorId);
        return repository.save(setting);
    }

    private SystemSetting latestOf(SystemSetting... settings) {
        SystemSetting latest = null;
        for (SystemSetting s : settings) {
            if (s == null) {
                continue;
            }
            if (latest == null || s.getUpdatedAt().isAfter(latest.getUpdatedAt())) {
                latest = s;
            }
        }
        return latest;
    }

    private String resolveSettingValue(Optional<SystemSetting> setting, String defaultValue) {
        return setting
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter((value) -> !value.isBlank())
                .orElse(defaultValue);
    }

    private boolean isPrPublishModeAvailable() {
        RuntimeSettings settings = getRuntimeSettings();
        String apiBaseUrl = normalizer.trimToEmpty(settings.scmApiBaseUrl());
        String apiToken = normalizer.trimToEmpty(settings.scmApiToken());
        return !apiBaseUrl.isBlank() && !apiToken.isBlank();
    }

    private void validateAiTimeoutSeconds(int aiTimeoutSeconds) {
        if (aiTimeoutSeconds < 10) {
            throw new ValidationException("ai_timeout_seconds must be at least 10");
        }
        if (aiTimeoutSeconds > 7200) {
            throw new ValidationException("ai_timeout_seconds must not exceed 7200");
        }
    }

    // ---- Public types ----

    public record RuntimeSettings(
            String workspaceRoot,
            String codingAgent,
            int aiTimeoutSeconds,
            boolean allowParallelRuns,
            String promptLanguage,
            String agentLaunchCommand,
            String agentInitCommand,
            boolean autoInitWhenNoRule,
            String agentSettingsJson,
            String agentSettingsJsonTemplate,
            boolean agentSettingsJsonEnabled,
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
    ) {}

    public record PublishModeOption(
            String value,
            String label
    ) {}

    public record AgentCommandResult(
            String codingAgent,
            String agentLaunchCommand,
            String agentInitCommand,
            boolean autoInitWhenNoRule,
            String agentSettingsJson,
            String agentSettingsJsonTemplate,
            boolean agentSettingsJsonEnabled
    ) {}
}
