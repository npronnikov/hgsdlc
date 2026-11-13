package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.Map;

/** One database snapshot for all process admission limits. */
public record AcpCapacityLimits(int total, int assistant, int benchmark) {
    public static AcpCapacityLimits from(Map<String, SystemSetting> settings) {
        int total = value(settings, SettingsService.ACP_MAX_LIVE_PROCESSES_KEY, 4);
        int assistant = value(settings, SettingsService.ASSISTANT_MAX_SESSIONS_KEY, 2);
        int benchmark = value(settings, SettingsService.BENCHMARK_MAX_SESSIONS_KEY, 1);
        // Preserve legacy limits, but do not enable benchmarks without room for ordinary Runs.
        if (assistant + benchmark >= total) benchmark = 0;
        return new AcpCapacityLimits(total, assistant, benchmark);
    }

    private static int value(Map<String, SystemSetting> settings, String key, int fallback) {
        SystemSetting setting = settings.get(key);
        return setting == null || setting.getSettingValue().isBlank()
                ? fallback : Integer.parseInt(setting.getSettingValue());
    }
}
