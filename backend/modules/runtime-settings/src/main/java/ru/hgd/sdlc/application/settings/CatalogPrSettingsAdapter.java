package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.port.out.CatalogPrSettingsReader;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.settings.SystemSetting;

/** Preserves saved destination lookup for pending and legacy catalog PR receipts. */
@Component
public class CatalogPrSettingsAdapter implements CatalogPrSettingsReader {
    private final WorkerSettingQueries settings;

    public CatalogPrSettingsAdapter(WorkerSettingQueries settings) {
        this.settings = settings;
    }

    @Override public String catalogRepoUrl() {
        return value(SettingsService.CATALOG_REPO_URL_KEY);
    }

    @Override public String catalogDefaultBranch() {
        return value(SettingsService.CATALOG_DEFAULT_BRANCH_KEY);
    }

    private String value(String key) {
        return settings.findById(key).map(SystemSetting::getSettingValue)
                .map(String::trim).orElse("");
    }
}
