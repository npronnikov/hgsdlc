package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

public record WorkerExecutionSettings(Function<String, Optional<SystemSetting>> settings) {
    public static final String REVISION_KEY = "_internal.settings_revision";

    public OptionalLong revision() {
        var setting = settings.apply(REVISION_KEY);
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
