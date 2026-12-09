package ru.hgd.sdlc.bootstrap;

import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.util.OptionalLong;

record WorkerExecutionSettings(SystemSettingStore settings) {
    OptionalLong revision() {
        var setting = settings.findSetting(SystemSettingStore.SETTINGS_REVISION_KEY);
        if (setting.isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            long revision = Long.parseLong(setting.get().getSettingValue());
            return revision >= 0 ? OptionalLong.of(revision) : OptionalLong.empty();
        } catch (NumberFormatException invalid) {
            return OptionalLong.empty();
        }
    }
}
