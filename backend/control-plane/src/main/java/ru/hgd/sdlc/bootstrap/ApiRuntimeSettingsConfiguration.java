package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.settings.FirstRunCatalogReaderImpl;
import ru.hgd.sdlc.adapters.rest.settings.CatalogRepairController;
import ru.hgd.sdlc.adapters.rest.settings.FirstRunSetupController;
import ru.hgd.sdlc.adapters.rest.settings.SettingsController;
import ru.hgd.sdlc.adapters.rest.settings.SettingsRestMapper;
import ru.hgd.sdlc.application.settings.FirstRunDefaultModel;
import ru.hgd.sdlc.application.settings.FirstRunSetupQuery;
import ru.hgd.sdlc.application.settings.PublishModeAvailabilityService;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.ScmProviderLifecycleAdapter;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Import({SettingsController.class, SettingsRestMapper.class, SettingsService.class, RuntimeSettingsAssembler.class,
        SystemSettingStore.class, PublishModeAvailabilityService.class, ScmProviderLifecycleAdapter.class,
        CatalogRepairController.class, ApiCatalogConfiguration.class,
        FirstRunSetupController.class, FirstRunSetupQuery.class, FirstRunDefaultModel.class, FirstRunCatalogReaderImpl.class})
public class ApiRuntimeSettingsConfiguration {
}
