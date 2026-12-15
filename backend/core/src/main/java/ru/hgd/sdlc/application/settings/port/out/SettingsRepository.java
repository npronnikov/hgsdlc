package ru.hgd.sdlc.application.settings.port.out;

import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.List;
import java.util.Optional;

public interface SettingsRepository {
    Optional<SystemSetting> findById(String key);

    List<SystemSetting> findAllById(List<String> keys);

    Optional<SystemSetting> lockById(String key);

    boolean existsById(String key);

    SystemSetting save(SystemSetting setting);

    List<SystemSetting> findAll();
}
