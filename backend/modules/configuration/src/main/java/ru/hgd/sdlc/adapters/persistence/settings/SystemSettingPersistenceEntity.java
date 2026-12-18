package ru.hgd.sdlc.adapters.persistence.settings;

import ru.hgd.sdlc.domain.settings.SystemSetting;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.*;

import java.time.Instant;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "SystemSetting")
@Table(name = "system_settings")
public class SystemSettingPersistenceEntity {
    @Id
    @Column(name = "setting_key", nullable = false, length = 128)
    private String settingKey;

    @Column(name = "setting_value", nullable = false, columnDefinition = "TEXT")
    private String settingValue;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "updated_by", length = 128)
    private String updatedBy;
    public static SystemSettingPersistenceEntity fromDomain(SystemSetting setting) {
        return SystemSettingPersistenceEntity.builder()
                .settingKey(setting.getSettingKey())
                .settingValue(setting.getSettingValue())
                .updatedAt(setting.getUpdatedAt())
                .updatedBy(setting.getUpdatedBy())
                .build();
    }

    public SystemSetting toDomain() {
        return SystemSetting.builder()
                .settingKey(settingKey)
                .settingValue(settingValue)
                .updatedAt(updatedAt)
                .updatedBy(updatedBy)
                .build();
    }
}
