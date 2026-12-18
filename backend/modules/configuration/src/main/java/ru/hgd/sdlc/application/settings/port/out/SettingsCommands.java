package ru.hgd.sdlc.application.settings.port.out;

import ru.hgd.sdlc.domain.settings.SystemSetting;
import java.util.Optional;

/** Technical persisted setting mutations. Callers own authorization, key semantics and transaction boundary. */
public interface SettingsCommands {
    Optional<SystemSetting> lockById(String key);
    SystemSetting save(SystemSetting setting);
}
