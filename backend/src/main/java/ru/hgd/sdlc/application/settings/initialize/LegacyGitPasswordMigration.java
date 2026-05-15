package ru.hgd.sdlc.application.settings.initialize;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Component
@Order(10)
public class LegacyGitPasswordMigration implements ApplicationRunner {

    private final SystemSettingStore systemSettingStore;

    public LegacyGitPasswordMigration(SystemSettingStore systemSettingStore) {
        this.systemSettingStore = systemSettingStore;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        String legacyValue = systemSettingStore.resolveSettingValue(
                systemSettingStore.findSetting(SettingsService.CATALOG_GIT_PASSWORD_KEY),
                ""
        );
        String scmTokenValue = systemSettingStore.resolveSettingValue(
                systemSettingStore.findSetting(SettingsService.CATALOG_SCM_API_TOKEN_KEY),
                ""
        );

        if (legacyValue.isBlank() || !scmTokenValue.isBlank()) {
            return;
        }

        systemSettingStore.upsert(SettingsService.CATALOG_SCM_API_TOKEN_KEY, legacyValue, "system");
        systemSettingStore.upsert(SettingsService.CATALOG_GIT_PASSWORD_KEY, "", "system");
    }
}
