package ru.hgd.sdlc.application.settings.port.in;

import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.command.UpdateCatalogSettingsCommand;
import ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand;

public interface SettingsCommandUseCase {
    SettingsService.RuntimeSettings updateRuntimeSettings(UpdateRuntimeSettingsCommand command);

    SettingsService.RuntimeSettings updateCatalogSettings(UpdateCatalogSettingsCommand command);
}
