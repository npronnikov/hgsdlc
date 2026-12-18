package ru.hgd.sdlc.application.settings.initialize;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.settings.port.out.SettingsCommands;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Instant;

@Component
public class CatalogSettingsSeedInitializer implements ApplicationRunner {
    private final WorkerSettingQueries repository;
    private final SettingsCommands commands;
    private final CatalogSeedProperties properties;

    public CatalogSettingsSeedInitializer(WorkerSettingQueries repository, SettingsCommands commands, CatalogSeedProperties properties) {
        this.repository = repository;
        this.commands = commands;
        this.properties = properties;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seedIfAbsent(SettingsService.CATALOG_REPO_URL_KEY, properties.getRepoUrl());
        seedIfAbsent(SettingsService.CATALOG_DEFAULT_BRANCH_KEY, properties.getDefaultBranch());
    }

    private void seedIfAbsent(String key, String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isBlank() || repository.existsById(key)) {
            return;
        }
        commands.save(SystemSetting.builder()
                .settingKey(key)
                .settingValue(normalized)
                .updatedAt(Instant.now())
                .updatedBy("seed")
                .build());
    }
}
