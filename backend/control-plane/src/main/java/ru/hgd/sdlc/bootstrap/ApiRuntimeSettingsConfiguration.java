package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.settings.FirstRunCatalogReaderImpl;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSecretRepositoryImpl;
import ru.hgd.sdlc.adapters.rest.settings.CatalogRepairController;
import ru.hgd.sdlc.adapters.rest.settings.CodingAgentModelsController;
import ru.hgd.sdlc.adapters.rest.settings.FirstRunSetupController;
import ru.hgd.sdlc.adapters.rest.settings.McpDiagnosticsController;
import ru.hgd.sdlc.adapters.rest.settings.McpSettingsController;
import ru.hgd.sdlc.adapters.rest.settings.ProjectMcpSettingsController;
import ru.hgd.sdlc.adapters.rest.settings.ScmProviderSettingsController;
import ru.hgd.sdlc.adapters.rest.settings.SettingsController;
import ru.hgd.sdlc.adapters.rest.settings.SettingsRestMapper;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.CatalogDestinationChangeGuard;
import ru.hgd.sdlc.application.settings.FirstRunDefaultModel;
import ru.hgd.sdlc.application.settings.FirstRunSetupQuery;
import ru.hgd.sdlc.application.settings.PublishModeAvailabilityService;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.ScmProviderLifecycleAdapter;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.SettingsWriteOperations;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.initialize.CatalogSeedProperties;
import ru.hgd.sdlc.application.settings.initialize.CatalogSettingsSeedInitializer;
import ru.hgd.sdlc.application.settings.mcp.McpSecretNameExtractor;
import ru.hgd.sdlc.application.settings.mcp.McpServerPreviewService;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsNormalizer;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsService;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsValidator;

@Import({SettingsController.class, SettingsRestMapper.class, SettingsService.class, RuntimeSettingsAssembler.class,
        SystemSettingStore.class, PublishModeAvailabilityService.class, ScmProviderLifecycleAdapter.class,
        CatalogRepairController.class, ApiCatalogConfiguration.class, CatalogSeedProperties.class, CatalogSettingsSeedInitializer.class,
        FirstRunSetupController.class, FirstRunSetupQuery.class, FirstRunDefaultModel.class, FirstRunCatalogReaderImpl.class,
        CodingAgentModelsController.class, ApiWorkerModelCatalogConfiguration.class,
        AgentWorkspaceSettings.class, AgentTemplateLoader.class, SettingsNormalizer.class, SettingsWriteOperations.class,
        McpSettingsController.class, ProjectMcpSettingsController.class, McpDiagnosticsController.class,
        McpRendererConfiguration.class,
        McpSettingsService.class, McpSettingsNormalizer.class, McpSettingsValidator.class, McpSecretNameExtractor.class,
        McpServerPreviewService.class, McpServerSecretRepositoryImpl.class,
        ScmProviderSettingsController.class, ScmProviderConfigService.class, CatalogDestinationChangeGuard.class})
public class ApiRuntimeSettingsConfiguration {
}
