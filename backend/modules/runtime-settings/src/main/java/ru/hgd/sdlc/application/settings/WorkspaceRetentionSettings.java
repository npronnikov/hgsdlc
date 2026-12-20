package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.settings.SystemSetting;

public record WorkspaceRetentionSettings(WorkerSettingQueries repository, SettingsNormalizer normalizer) {
    // Legacy key retained for REST compatibility.
    public static final String DISK_MIN_FREE_GB_KEY = "runtime.disk_min_free_gb";
    public static final String WORKSPACE_RETENTION_DAYS_TERMINAL_KEY = "runtime.workspace_retention_days_terminal";
    // Legacy key retained for REST compatibility.
    public static final String WORKSPACE_RETENTION_DAYS_ACTIVE_KEY = "runtime.workspace_retention_days_active";
    public static final String WORKSPACE_CLEANUP_CRON_KEY = "runtime.workspace_cleanup_cron";
    public static final String DAILY_CLEANUP_CRON = "0 0 3 * * *";

    public int getDiskMinFreeGb() {
        return normalizer.resolveDiskMinFreeGb(
                repository.findById(DISK_MIN_FREE_GB_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public int getWorkspaceRetentionDaysTerminal() {
        return normalizer.resolveWorkspaceRetentionDaysTerminal(
                repository.findById(WORKSPACE_RETENTION_DAYS_TERMINAL_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public int getWorkspaceRetentionDaysActive() {
        return normalizer.resolveWorkspaceRetentionDaysActive(
                repository.findById(WORKSPACE_RETENTION_DAYS_ACTIVE_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }

    public String getWorkspaceCleanupCron() {
        return normalizer.resolveWorkspaceCleanupCron(
                repository.findById(WORKSPACE_CLEANUP_CRON_KEY)
                        .map(SystemSetting::getSettingValue)
                        .orElse(null)
        );
    }
}
