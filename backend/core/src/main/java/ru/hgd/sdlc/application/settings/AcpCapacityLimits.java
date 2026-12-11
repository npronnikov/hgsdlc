package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.Map;

/** One database snapshot for all process admission limits. */
public record AcpCapacityLimits(int total, int assistant, int benchmark) {
    static final String ACP_MAX_LIVE_PROCESSES_KEY = "runtime.acp_max_live_processes";
    static final String ASSISTANT_MAX_SESSIONS_KEY = "runtime.assistant_max_sessions";
    static final String BENCHMARK_MAX_SESSIONS_KEY = "runtime.benchmark_max_sessions";

    public static AcpCapacityLimits from(Map<String, SystemSetting> settings) {
        int total = value(settings, ACP_MAX_LIVE_PROCESSES_KEY, 4);
        int assistant = value(settings, ASSISTANT_MAX_SESSIONS_KEY, 2);
        int benchmark = value(settings, BENCHMARK_MAX_SESSIONS_KEY, 1);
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
