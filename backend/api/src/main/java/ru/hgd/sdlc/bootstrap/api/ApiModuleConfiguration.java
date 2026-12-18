package ru.hgd.sdlc.bootstrap.api;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.hgd.sdlc.adapters.internal.worker.WorkerFailureSnapshotClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpProtocolConfiguration;
import ru.hgd.sdlc.adapters.persistence.execution.FailureSnapshotRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSecretRepositoryImpl;
import ru.hgd.sdlc.adapters.rest.external.ExternalRuntimeController;
import ru.hgd.sdlc.adapters.rest.useractivity.ActivityDecisionBodyAdvice;
import ru.hgd.sdlc.adapters.rest.useractivity.ActivityEntityChanges;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityProjection;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityResolver;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityController;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityRestMapper;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivitySettingsController;
import ru.hgd.sdlc.adapters.rest.system.HealthController;
import ru.hgd.sdlc.adapters.rest.auth.LoginFailureAdvice;
import ru.hgd.sdlc.adapters.rest.auth.UserManagementController;
import ru.hgd.sdlc.adapters.rest.auth.UserManagementRestMapper;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowReadController;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.WorkflowRestMapper;
import ru.hgd.sdlc.adapters.rest.project.ProjectController;
import ru.hgd.sdlc.adapters.rest.project.ProjectRestMapper;
import ru.hgd.sdlc.adapters.rest.runtime.RunScheduleController;
import ru.hgd.sdlc.adapters.rest.runtime.RunScheduleRestMapper;
import ru.hgd.sdlc.adapters.rest.settings.ApiKeySettingsController;
import ru.hgd.sdlc.adapters.rest.settings.CodingAgentModelsController;
import ru.hgd.sdlc.adapters.rest.settings.McpSettingsController;
import ru.hgd.sdlc.adapters.rest.settings.ProjectMcpSettingsController;
import ru.hgd.sdlc.adapters.rest.settings.ScmProviderSettingsController;
import ru.hgd.sdlc.adapters.rest.system.AppVersionController;
import ru.hgd.sdlc.adapters.rest.team.AdminTeamController;
import ru.hgd.sdlc.adapters.rest.team.TeamController;
import ru.hgd.sdlc.adapters.rest.webhook.WebhookController;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries;
import ru.hgd.sdlc.application.assistant.service.AssistantModelCatalog;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.auth.UserManagementService;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrap;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrapService;
import ru.hgd.sdlc.application.auth.initialize.PasswordSecretReader;
import ru.hgd.sdlc.application.auth.initialize.SeedUserInitializer;
import ru.hgd.sdlc.application.catalog.workflow.FlowReadService;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RoutedFailureSnapshots;
import ru.hgd.sdlc.application.execution.service.RoutedRunContinuation;
import ru.hgd.sdlc.application.execution.service.RoutedRunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.project.ProjectCommitSettingsService;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.ProjectRulesTemplateService;
import ru.hgd.sdlc.application.project.ProjectScmProviderValidator;
import ru.hgd.sdlc.application.project.ProjectService;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.CatalogDestinationChangeGuard;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.SettingsWriteOperations;
import ru.hgd.sdlc.application.settings.mcp.McpSecretNameExtractor;
import ru.hgd.sdlc.application.settings.mcp.McpServerPreviewService;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsNormalizer;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsService;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsValidator;
import ru.hgd.sdlc.application.system.AppVersionService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityViewCoalescer;
import ru.hgd.sdlc.application.team.TeamService;
import ru.hgd.sdlc.bootstrap.ApiAssistantConfiguration;
import ru.hgd.sdlc.bootstrap.ApiDashboardConfiguration;
import ru.hgd.sdlc.bootstrap.ApiAuthConfiguration;
import ru.hgd.sdlc.bootstrap.ApiBenchmarkAuthoringConfiguration;
import ru.hgd.sdlc.bootstrap.ApiBenchmarkCommandConfiguration;
import ru.hgd.sdlc.bootstrap.ApiBenchmarkReadConfiguration;
import ru.hgd.sdlc.bootstrap.ApiBenchmarkReportReadConfiguration;
import ru.hgd.sdlc.bootstrap.ApiExternalAdapterConfiguration;
import ru.hgd.sdlc.bootstrap.ApiExternalGateCallbackConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunCreationConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunPreflightConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunPurgeConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunReadConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunWorkspaceConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRuntimeSettingsConfiguration;
import ru.hgd.sdlc.bootstrap.ApiServerStateConfiguration;
import ru.hgd.sdlc.bootstrap.ApiWorkerDrainConfiguration;
import ru.hgd.sdlc.bootstrap.ApiWorkerModelCatalogConfiguration;
import ru.hgd.sdlc.bootstrap.CoreRuntimeSupportConfiguration;
import ru.hgd.sdlc.bootstrap.McpRendererConfiguration;
import ru.hgd.sdlc.bootstrap.OwnedRunAdmissionConfiguration;
import ru.hgd.sdlc.bootstrap.RoleRunScheduleConfiguration;
import ru.hgd.sdlc.bootstrap.RunCreationConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerObservabilityHttpConfiguration;

import ru.hgd.sdlc.adapters.rest.StrayAsyncDispatchInterceptor;

import ru.hgd.sdlc.bootstrap.WebMvcConfig;

import ru.hgd.sdlc.application.settings.initialize.CatalogSeedProperties;

import ru.hgd.sdlc.application.settings.initialize.CatalogSettingsSeedInitializer;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Import({
        CoreRuntimeSupportConfiguration.class,
        WebMvcConfig.class, StrayAsyncDispatchInterceptor.class,
        CatalogSeedProperties.class, CatalogSettingsSeedInitializer.class,
        ApiAuthConfiguration.class, HealthController.class, ApiDashboardConfiguration.class, ExternalRuntimeController.class,
        ApiAssistantConfiguration.class, AssistantModelCatalog.class,
        UserAccountPolicy.class, InitialAdminBootstrap.class, InitialAdminBootstrapService.class,
        PasswordSecretReader.class, SeedUserInitializer.class,
        UserManagementController.class, UserManagementRestMapper.class, UserManagementService.class,
        AdminTeamController.class, TeamController.class, TeamService.class,
        ApiRunWorkspaceConfiguration.class, ApiWorkerDrainConfiguration.class, ApiBenchmarkReadConfiguration.class,
        ApiBenchmarkAuthoringConfiguration.class, ApiBenchmarkCommandConfiguration.class,
        ApiBenchmarkReportReadConfiguration.class, BenchmarkReportQueries.class,
        BenchmarkJudgeDefaults.class,
        ApiExternalGateCallbackConfiguration.class, ApiExternalAdapterConfiguration.class,
        ApiDebugContinuationConfiguration.class, ApiGateConversationRoutesConfiguration.class, ApiTakeoverConfiguration.class,
        ApiServerStateConfiguration.class, ApiRuntimeSettingsConfiguration.class,
        WorkerHttpProtocolConfiguration.class, WorkerObservabilityHttpConfiguration.class, WebhookController.class,
        OwnedRunAdmissionConfiguration.class, OwnedRunStopService.class, RunWorkerApplicationService.class,
        ApiWorkerModelCatalogConfiguration.class, RunCreationConfiguration.class, ApiRunCreationConfiguration.class,
        ApiRunPreflightConfiguration.class, ApiRunReadConfiguration.class, ApiRunPurgeConfiguration.class, WorkerFailureSnapshotClient.class,
        FailureSnapshotRepositoryImpl.class, RoutedFailureSnapshots.class,
        RoutedRunFailureSnapshotAvailability.class, RoutedRunContinuation.class,
        ApiFlowAuthoringConfiguration.class, FlowReadController.class, FlowReadService.class, WorkflowRestMapper.class,
        ProjectController.class, ProjectRestMapper.class, ProjectService.class, ProjectScmProviderValidator.class,
        ApiLaunchProfileConfiguration.class,
        ProjectCommitSettingsService.class, ProjectRulesTemplateService.class, ProjectPublicationTemplateService.class,
        ProjectPublicationTemplatesRepositoryImpl.class, InstructionTemplateRenderer.class, RepositoryRulesBootstrapSection.class,
        CodingAgentModelsController.class, AgentWorkspaceSettings.class, AgentTemplateLoader.class, SettingsNormalizer.class,
        ApiKeySettingsController.class, McpSettingsController.class, ProjectMcpSettingsController.class,
        McpRendererConfiguration.class, McpSettingsService.class, McpSettingsNormalizer.class,
        McpSettingsValidator.class, McpSecretNameExtractor.class, McpServerPreviewService.class,
        McpServerSecretRepositoryImpl.class, ScmProviderSettingsController.class, ScmProviderConfigService.class,
        CatalogDestinationChangeGuard.class, SettingsWriteOperations.class,
        RoleRunScheduleConfiguration.class, RunScheduleController.class, RunScheduleRestMapper.class,
        AppVersionController.class, AppVersionService.class,
        UserActivityHttpInterceptor.class, ActivityDecisionBodyAdvice.class, LoginFailureAdvice.class,
        ActivityEntityChanges.class, ActivityEntityProjection.class, ActivityEntityResolver.class,
        UserActivityRestMapper.class, UserActivityController.class, UserActivitySettingsController.class,
        UserActivitySettingsService.class, UserActivityQueryService.class, UserActivityViewCoalescer.class
})
public class ApiModuleConfiguration {
    @Bean
    ApplicationListener<ApplicationReadyEvent> apiLaunchAdmission(RuntimeStartupAdmission admission) {
        return event -> admission.applicationReady();
    }
}
