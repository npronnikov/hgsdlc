package ru.hgd.sdlc.application.settings.initialize;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Instant;
import java.util.Optional;

@Component
@Order(10)
public class LegacyGitPasswordMigration implements ApplicationRunner {

    private final SettingsRepository repository;

    public LegacyGitPasswordMigration(SettingsRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Optional<SystemSetting> gitPasswordSetting = repository.findById(SettingsService.CATALOG_GIT_PASSWORD_KEY);
        Optional<SystemSetting> scmApiTokenSetting = repository.findById(SettingsService.CATALOG_SCM_API_TOKEN_KEY);
        migrate(gitPasswordSetting, scmApiTokenSetting);
    }

    private void migrate(Optional<SystemSetting> gitPasswordSetting, Optional<SystemSetting> scmApiTokenSetting) {
        String legacyValue = trimToEmpty(gitPasswordSetting.map(SystemSetting::getSettingValue).orElse(""));
        String scmTokenValue = trimToEmpty(scmApiTokenSetting.map(SystemSetting::getSettingValue).orElse(""));
        if (legacyValue.isBlank() || !scmTokenValue.isBlank()) {
            return;
        }
        Instant now = Instant.now();
        SystemSetting tokenSetting = scmApiTokenSetting
                .orElseGet(() -> SystemSetting.builder().settingKey(SettingsService.CATALOG_SCM_API_TOKEN_KEY).build());
        tokenSetting.setSettingValue(legacyValue);
        tokenSetting.setUpdatedAt(now);
        tokenSetting.setUpdatedBy("system");
        repository.save(tokenSetting);

        SystemSetting legacySetting = gitPasswordSetting
                .orElseGet(() -> SystemSetting.builder().settingKey(SettingsService.CATALOG_GIT_PASSWORD_KEY).build());
        legacySetting.setSettingValue("");
        legacySetting.setUpdatedAt(now);
        legacySetting.setUpdatedBy("system");
        repository.save(legacySetting);
    }

    private String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
