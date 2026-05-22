package ru.hgd.sdlc.adapters.persistence.settings;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

public interface SettingsJpaRepository extends JpaRepository<SystemSetting, String> {
}
