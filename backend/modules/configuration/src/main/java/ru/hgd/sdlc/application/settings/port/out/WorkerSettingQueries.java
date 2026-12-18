package ru.hgd.sdlc.application.settings.port.out;

import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.List;
import java.util.Optional;

/** Read-only technical settings store for runtime and configuration queries. Business key policy remains with its owner. */
public interface WorkerSettingQueries {
    Optional<SystemSetting> findById(String key);
    List<SystemSetting> findAllById(List<String> keys);
    boolean existsById(String key);
    List<SystemSetting> findAll();
}
