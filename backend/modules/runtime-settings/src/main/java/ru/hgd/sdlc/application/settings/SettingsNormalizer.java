package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

@Component
public class SettingsNormalizer implements PromptLanguagePolicy {

    private static final ObjectReader AGENT_SETTINGS = new ObjectMapper().readerFor(ObjectNode.class)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final String DEFAULT_CATALOG_DEFAULT_BRANCH = "";
    private static final String DEFAULT_CATALOG_PUBLISH_MODE = "pr";
    private static final String DEFAULT_CATALOG_SCM_PROVIDER = "github";
    private static final String DEFAULT_CATALOG_GITHUB_API_BASE_URL = "https://api.github.com";
    public static final String DEFAULT_LOCAL_GIT_USERNAME = ru.hgd.sdlc.application.settings.port.out.CatalogRuntimeSettingsReader.DEFAULT_LOCAL_GIT_USERNAME;
    public static final String DEFAULT_LOCAL_GIT_EMAIL = ru.hgd.sdlc.application.settings.port.out.CatalogRuntimeSettingsReader.DEFAULT_LOCAL_GIT_EMAIL;
    private static final int DEFAULT_DISK_MIN_FREE_GB = 10;
    private static final int MIN_DISK_MIN_FREE_GB = 0;
    private static final int MAX_DISK_MIN_FREE_GB = 1024;
    private static final int DEFAULT_WORKSPACE_RETENTION_DAYS_TERMINAL = 120;
    private static final int DEFAULT_WORKSPACE_RETENTION_DAYS_ACTIVE = 10;
    private static final int MIN_WORKSPACE_RETENTION_DAYS = 1;
    private static final int MAX_WORKSPACE_RETENTION_DAYS = 3650;
    private static final int DEFAULT_SERVER_METRIC_INTERVAL_SECONDS = 30;
    private static final int MIN_SERVER_METRIC_INTERVAL_SECONDS = 5;
    private static final int MAX_SERVER_METRIC_INTERVAL_SECONDS = 3600;
    private static final int DEFAULT_SERVER_METRIC_RETENTION_DAYS = 7;
    private static final int MIN_SERVER_METRIC_RETENTION_DAYS = 1;
    private static final int MAX_SERVER_METRIC_RETENTION_DAYS = 90;
    private static final String DEFAULT_PROMPT_LANGUAGE = "en";

    @Value("${hgsdlc.scheduler.zone:}")
    private String schedulerZone = "";

    public String normalizeBranch(String branch) {
        if (branch == null || branch.isBlank()) {
            return DEFAULT_CATALOG_DEFAULT_BRANCH;
        }
        return branch.trim();
    }

    public String normalizePublishMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return DEFAULT_CATALOG_PUBLISH_MODE;
        }
        String normalized = mode.trim().toLowerCase();
        if (!normalized.equals("local")
                && !normalized.equals("pr")
                && !normalized.equals("branch")
                && !normalized.equals("direct_push")) {
            throw new ValidationException("publish_mode must be local, branch, direct_push or pr");
        }
        return normalized;
    }

    public String normalizeScmProvider(String provider) {
        String normalized = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        if (normalized.isBlank()) {
            return DEFAULT_CATALOG_SCM_PROVIDER;
        }
        return normalized;
    }

    public String normalizeScmApiBaseUrl(String provider, String rawBaseUrl) {
        String normalizedProvider = normalizeScmProvider(provider);
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            if ("github".equals(normalizedProvider)) {
                return DEFAULT_CATALOG_GITHUB_API_BASE_URL;
            }
            return "";
        }
        String trimmed = rawBaseUrl.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            throw new ValidationException("scm_api_base_url must start with http:// or https://");
        }
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    public String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    public String normalizeLocalGitUsername(String username) {
        if (username == null || username.isBlank()) {
            return DEFAULT_LOCAL_GIT_USERNAME;
        }
        return username.trim();
    }

    public String normalizeLocalGitEmail(String email) {
        if (email == null || email.isBlank()) {
            return DEFAULT_LOCAL_GIT_EMAIL;
        }
        return email.trim();
    }

    public String normalizeWorkspaceRoot(String workspaceRoot) {
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            throw new ValidationException("workspace_root is required");
        }
        java.nio.file.Path path = java.nio.file.Path.of(workspaceRoot.trim()).toAbsolutePath().normalize();
        if (!path.isAbsolute()) {
            throw new ValidationException("workspace_root must be an absolute path");
        }
        return path.toString();
    }

    public String normalizePromptLanguage(String language) {
        if (language == null || language.isBlank()) {
            return DEFAULT_PROMPT_LANGUAGE;
        }
        String normalized = language.trim().toLowerCase(Locale.ROOT);
        if (!normalized.equals("en") && !normalized.equals("ru")) {
            throw new ValidationException("prompt_language must be en or ru");
        }
        return normalized;
    }

    public int normalizeDiskMinFreeGb(int diskMinFreeGb) {
        if (diskMinFreeGb < MIN_DISK_MIN_FREE_GB) {
            throw new ValidationException("disk_min_free_gb must be at least " + MIN_DISK_MIN_FREE_GB);
        }
        if (diskMinFreeGb > MAX_DISK_MIN_FREE_GB) {
            throw new ValidationException("disk_min_free_gb must not exceed " + MAX_DISK_MIN_FREE_GB);
        }
        return diskMinFreeGb;
    }

    public int resolveDiskMinFreeGb(String diskMinFreeGb) {
        if (diskMinFreeGb == null || diskMinFreeGb.isBlank()) {
            return DEFAULT_DISK_MIN_FREE_GB;
        }
        try {
            return normalizeDiskMinFreeGb(Integer.parseInt(diskMinFreeGb.trim()));
        } catch (NumberFormatException ex) {
            throw new ValidationException("disk_min_free_gb must be an integer");
        }
    }

    public int normalizeWorkspaceRetentionDaysTerminal(int retentionDays) {
        return normalizeWorkspaceRetentionDays("workspace_retention_days_terminal", retentionDays);
    }

    public int normalizeWorkspaceRetentionDaysActive(int retentionDays) {
        return normalizeWorkspaceRetentionDays("workspace_retention_days_active", retentionDays);
    }

    public int resolveWorkspaceRetentionDaysTerminal(String retentionDays) {
        return resolveWorkspaceRetentionDays(
                "workspace_retention_days_terminal",
                retentionDays,
                DEFAULT_WORKSPACE_RETENTION_DAYS_TERMINAL
        );
    }

    public int resolveWorkspaceRetentionDaysActive(String retentionDays) {
        return resolveWorkspaceRetentionDays(
                "workspace_retention_days_active",
                retentionDays,
                DEFAULT_WORKSPACE_RETENTION_DAYS_ACTIVE
        );
    }

    private int resolveWorkspaceRetentionDays(String fieldName, String retentionDays, int defaultValue) {
        if (retentionDays == null || retentionDays.isBlank()) {
            return defaultValue;
        }
        try {
            return normalizeWorkspaceRetentionDays(fieldName, Integer.parseInt(retentionDays.trim()));
        } catch (NumberFormatException ex) {
            throw new ValidationException(fieldName + " must be an integer");
        }
    }

    private int normalizeWorkspaceRetentionDays(String fieldName, int retentionDays) {
        if (retentionDays < MIN_WORKSPACE_RETENTION_DAYS) {
            throw new ValidationException(fieldName + " must be at least " + MIN_WORKSPACE_RETENTION_DAYS);
        }
        if (retentionDays > MAX_WORKSPACE_RETENTION_DAYS) {
            throw new ValidationException(fieldName + " must not exceed " + MAX_WORKSPACE_RETENTION_DAYS);
        }
        return retentionDays;
    }

    public int normalizeAcpMaxLiveProcesses(int maxLiveProcesses) {
        if (maxLiveProcesses < 1) {
            throw new ValidationException("acp_max_live_processes must be at least 1");
        }
        if (maxLiveProcesses > 64) {
            throw new ValidationException("acp_max_live_processes must not exceed 64");
        }
        return maxLiveProcesses;
    }

    public int normalizeBenchmarkMaxSessions(int value) {
        if (value < 0 || value > 64) throw new ValidationException("benchmark_max_sessions must be between 0 and 64");
        return value;
    }

    public int normalizeAssistantMaxSessions(int maxSessions) {
        if (maxSessions < 0) {
            throw new ValidationException("assistant_max_sessions must be at least 0");
        }
        if (maxSessions > 64) {
            throw new ValidationException("assistant_max_sessions must not exceed 64");
        }
        return maxSessions;
    }

    public int normalizeAssistantCharsPerToken(int charsPerToken) {
        if (charsPerToken < 1) {
            throw new ValidationException("assistant_chars_per_token must be at least 1");
        }
        if (charsPerToken > 20) {
            throw new ValidationException("assistant_chars_per_token must not exceed 20");
        }
        return charsPerToken;
    }

    public int normalizeAssistantStalenessMarginTokens(int stalenessMarginTokens) {
        if (stalenessMarginTokens < 1000) {
            throw new ValidationException("assistant_staleness_margin_tokens must be at least 1000");
        }
        if (stalenessMarginTokens > 1000000) {
            throw new ValidationException("assistant_staleness_margin_tokens must not exceed 1000000");
        }
        return stalenessMarginTokens;
    }

    public int normalizeAssistantTurnTimeoutSeconds(int turnTimeoutSeconds) {
        if (turnTimeoutSeconds < 10) {
            throw new ValidationException("assistant_turn_timeout_seconds must be at least 10");
        }
        if (turnTimeoutSeconds > 3600) {
            throw new ValidationException("assistant_turn_timeout_seconds must not exceed 3600");
        }
        return turnTimeoutSeconds;
    }

    public String normalizeWorkspaceCleanupCron(String cron) {
        if (cron == null || cron.isBlank()) {
            throw new ValidationException("workspace_cleanup_cron is required");
        }
        String trimmed = cron.trim();
        try {
            CronExpression.parse(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid workspace_cleanup_cron: " + trimmed);
        }
        return trimmed;
    }

    public String validateWorkspaceCleanupCronForScheduling(String cron) {
        String normalized = normalizeWorkspaceCleanupCron(cron);
        ZoneId zone = schedulerZone.isBlank() ? ZoneId.systemDefault() : ZoneId.of(schedulerZone);
        if (CronExpression.parse(normalized).next(ZonedDateTime.now(zone)) == null) {
            throw new ValidationException("workspace_cleanup_cron has no future execution date");
        }
        return normalized;
    }

    public String resolveWorkspaceCleanupCron(String cron) {
        if (cron == null || cron.isBlank()) {
            return WorkspaceRetentionSettings.DAILY_CLEANUP_CRON;
        }
        return normalizeWorkspaceCleanupCron(cron);
    }

    public int normalizeServerMetricIntervalSeconds(int intervalSeconds) {
        if (intervalSeconds < MIN_SERVER_METRIC_INTERVAL_SECONDS) {
            throw new ValidationException("server_metric_interval_seconds must be at least " + MIN_SERVER_METRIC_INTERVAL_SECONDS);
        }
        if (intervalSeconds > MAX_SERVER_METRIC_INTERVAL_SECONDS) {
            throw new ValidationException("server_metric_interval_seconds must not exceed " + MAX_SERVER_METRIC_INTERVAL_SECONDS);
        }
        return intervalSeconds;
    }

    public int resolveServerMetricIntervalSeconds(String intervalSeconds) {
        if (intervalSeconds == null || intervalSeconds.isBlank()) {
            return DEFAULT_SERVER_METRIC_INTERVAL_SECONDS;
        }
        try {
            return normalizeServerMetricIntervalSeconds(Integer.parseInt(intervalSeconds.trim()));
        } catch (NumberFormatException ex) {
            throw new ValidationException("server_metric_interval_seconds must be an integer");
        }
    }

    public int normalizeServerMetricRetentionDays(int retentionDays) {
        if (retentionDays < MIN_SERVER_METRIC_RETENTION_DAYS) {
            throw new ValidationException("server_metric_retention_days must be at least " + MIN_SERVER_METRIC_RETENTION_DAYS);
        }
        if (retentionDays > MAX_SERVER_METRIC_RETENTION_DAYS) {
            throw new ValidationException("server_metric_retention_days must not exceed " + MAX_SERVER_METRIC_RETENTION_DAYS);
        }
        return retentionDays;
    }

    public int resolveServerMetricRetentionDays(String retentionDays) {
        if (retentionDays == null || retentionDays.isBlank()) {
            return DEFAULT_SERVER_METRIC_RETENTION_DAYS;
        }
        try {
            return normalizeServerMetricRetentionDays(Integer.parseInt(retentionDays.trim()));
        } catch (NumberFormatException ex) {
            throw new ValidationException("server_metric_retention_days must be an integer");
        }
    }

    public int normalizeSchedulerHistoryRetentionDays(int retentionDays) {
        if (retentionDays < 1) {
            throw new ValidationException("scheduler_history_retention_days must be at least 1");
        }
        return retentionDays;
    }

    public int resolveSchedulerHistoryRetentionDays(String retentionDays) {
        if (retentionDays == null || retentionDays.isBlank()) {
            return 7;
        }
        try {
            return normalizeSchedulerHistoryRetentionDays(Integer.parseInt(retentionDays.trim()));
        } catch (NumberFormatException ex) {
            throw new ValidationException("scheduler_history_retention_days must be an integer");
        }
    }

    public int normalizeAssistantChatRetentionDays(int retentionDays) {
        if (retentionDays < 0) {
            throw new ValidationException("assistant_chat_retention_days must be at least 0");
        }
        return retentionDays;
    }

    public int resolveAssistantChatRetentionDays(String retentionDays) {
        if (retentionDays == null || retentionDays.isBlank()) {
            return 30;
        }
        try {
            return normalizeAssistantChatRetentionDays(Integer.parseInt(retentionDays.trim()));
        } catch (NumberFormatException ex) {
            throw new ValidationException("assistant_chat_retention_days must be an integer");
        }
    }

    public String normalizeCodingAgent(String codingAgent) {
        if (codingAgent == null || codingAgent.isBlank()) {
            throw new ValidationException("coding_agent is required");
        }
        return codingAgent.trim().toLowerCase().replace('-', '_');
    }

    public String normalizeDefaultCodingModel(String defaultCodingModel) {
        if (defaultCodingModel == null || defaultCodingModel.isBlank()) {
            return null;
        }
        return defaultCodingModel.trim();
    }

    public String normalizeAgentLaunchCommand(String command) {
        if (command == null || command.isBlank()) {
            throw new ValidationException("agent_launch_command is required");
        }
        return command.trim();
    }

    public String normalizeAgentSettingsJson(String settingsJson) {
        if (settingsJson == null || settingsJson.isBlank()) {
            return "";
        }
        try {
            if (AGENT_SETTINGS.readValue(settingsJson) != null) {
                return settingsJson;
            }
        } catch (JsonProcessingException ignored) {
            // Parser messages can include credentials from the input.
        }
        throw new ValidationException("agent_settings_json must be a JSON object");
    }
}
