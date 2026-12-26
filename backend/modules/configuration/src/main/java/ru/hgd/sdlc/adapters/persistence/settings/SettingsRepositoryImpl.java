package ru.hgd.sdlc.adapters.persistence.settings;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.List;
import java.util.Optional;
@Transactional
public class SettingsRepositoryImpl implements SettingsRepository {
    private final SettingsJpaRepository repository;
    public SettingsRepositoryImpl(SettingsJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<SystemSetting> findById(String key) {
        return repository.findById(key).map(SystemSettingPersistenceEntity::toDomain);
    }
    @Override
    public List<SystemSetting> findAllById(List<String> keys) {
        return repository.findAllById(keys).stream().map(SystemSettingPersistenceEntity::toDomain).toList();
    }
    @Override
    public Optional<SystemSetting> lockById(String key) {
        return repository.lockById(key).map(SystemSettingPersistenceEntity::toDomain);
    }
    @Override
    public boolean existsById(String key) {
        return repository.existsById(key);
    }
    @Override
    public SystemSetting save(SystemSetting setting) {
        return repository.save(SystemSettingPersistenceEntity.fromDomain(setting)).toDomain();
    }
    @Override
    public List<SystemSetting> findAll() {
        // Old installations may still have per-agent JSON rows. Never hydrate their contents.
        return repository.findAllExcludingPrefix("runtime.agent_settings_json").stream()
                .map(SystemSettingPersistenceEntity::toDomain).toList();
    }
}
