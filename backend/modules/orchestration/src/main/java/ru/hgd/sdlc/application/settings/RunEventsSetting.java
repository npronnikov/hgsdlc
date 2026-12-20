package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

public final class RunEventsSetting {
    public static final String KEY = "runtime.events.runs.enabled";

    private RunEventsSetting() {
    }

    public static boolean isEnabled(WorkerSettingQueries settings) {
        return settings.findById(KEY).map(setting -> Boolean.parseBoolean(setting.getSettingValue())).orElse(false);
    }
}
