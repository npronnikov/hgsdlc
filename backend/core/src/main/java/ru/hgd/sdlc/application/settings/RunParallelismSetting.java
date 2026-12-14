package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

public final class RunParallelismSetting {
    public static final String KEY = "runtime.allow_parallel_runs";

    private RunParallelismSetting() {
    }

    public static boolean isAllowed(SettingsRepository settings) {
        return settings.findById(KEY)
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(false);
    }
}
