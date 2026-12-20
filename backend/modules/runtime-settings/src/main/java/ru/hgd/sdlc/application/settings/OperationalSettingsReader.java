package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.List;
import java.util.stream.Collectors;

/** Read-only operational settings shared by application roles. */
public class OperationalSettingsReader {
    private final WorkerSettingQueries repository;
    private final SettingsNormalizer normalizer;

    public OperationalSettingsReader(WorkerSettingQueries repository, SettingsNormalizer normalizer) {
        this.repository = repository;
        this.normalizer = normalizer;
    }

    public int getSchedulerHistoryRetentionDays() {
        return normalizer.resolveSchedulerHistoryRetentionDays(
                repository.findById(SettingsService.SCHEDULER_HISTORY_RETENTION_DAYS_KEY)
                        .map(SystemSetting::getSettingValue).orElse(null));
    }

    public int getAssistantChatRetentionDays() {
        return normalizer.resolveAssistantChatRetentionDays(
                repository.findById(SettingsService.ASSISTANT_CHAT_RETENTION_DAYS_KEY)
                        .map(SystemSetting::getSettingValue).orElse(null));
    }

    public ServerMetricSettings.Schedule readMetricSchedule() {
        var values = repository.findAllById(List.of(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY,
                        SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY)).stream()
                .collect(Collectors.toMap(SystemSetting::getSettingKey, SystemSetting::getSettingValue));
        return new ServerMetricSettings.Schedule(
                normalizer.resolveServerMetricIntervalSeconds(values.get(SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY)),
                normalizer.resolveServerMetricRetentionDays(values.get(SettingsService.SERVER_METRIC_RETENTION_DAYS_KEY)));
    }
}
