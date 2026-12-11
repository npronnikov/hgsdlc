package ru.hgd.sdlc.adapters.persistence.settings;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.Optional;

public interface SettingsJpaRepository extends JpaRepository<SystemSetting, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SystemSetting s where s.settingKey = :key")
    Optional<SystemSetting> lockById(@Param("key") String key);
}
