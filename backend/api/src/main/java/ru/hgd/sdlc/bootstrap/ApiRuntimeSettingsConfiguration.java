package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.CatalogOwnerHttp;
import ru.hgd.sdlc.adapters.internal.worker.WorkerCatalogRepairClient;
import ru.hgd.sdlc.adapters.rest.settings.CatalogRepairController;
import ru.hgd.sdlc.adapters.rest.settings.SettingsController;
import ru.hgd.sdlc.adapters.rest.settings.SettingsRestMapper;
import ru.hgd.sdlc.application.settings.CatalogMirrorCleanup;
import ru.hgd.sdlc.application.settings.PublishModeAvailabilityService;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Import({SettingsController.class, SettingsRestMapper.class, SettingsService.class, RuntimeSettingsAssembler.class,
        SystemSettingStore.class, PublishModeAvailabilityService.class, CatalogMirrorCleanup.class,
        CatalogRepairController.class, CatalogOwnerHttp.class, WorkerCatalogRepairClient.class})
public class ApiRuntimeSettingsConfiguration {
}
