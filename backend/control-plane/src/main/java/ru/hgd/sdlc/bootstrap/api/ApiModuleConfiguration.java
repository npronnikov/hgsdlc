package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpProtocolConfiguration;
import ru.hgd.sdlc.adapters.rest.StrayAsyncDispatchInterceptor;
import ru.hgd.sdlc.adapters.rest.auth.LoginFailureAdvice;
import ru.hgd.sdlc.adapters.rest.external.ExternalApiAccess;
import ru.hgd.sdlc.adapters.rest.external.ExternalCatalogController;
import ru.hgd.sdlc.adapters.rest.external.ExternalCatalogQuery;
import ru.hgd.sdlc.adapters.rest.external.ExternalProjectController;
import ru.hgd.sdlc.adapters.rest.external.ExternalProjectQuery;
import ru.hgd.sdlc.adapters.rest.external.ExternalRuntimeController;
import ru.hgd.sdlc.adapters.rest.runtime.RunScheduleController;
import ru.hgd.sdlc.adapters.rest.runtime.RunScheduleRestMapper;
import ru.hgd.sdlc.adapters.rest.system.AppVersionController;
import ru.hgd.sdlc.adapters.rest.system.HealthController;
import ru.hgd.sdlc.adapters.rest.webhook.WebhookController;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunScheduleViews;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.system.AppVersionService;
import ru.hgd.sdlc.bootstrap.ApiAssistantConfiguration;
import ru.hgd.sdlc.bootstrap.ApiAuthConfiguration;
import ru.hgd.sdlc.bootstrap.ApiBenchmarkAuthoringConfiguration;
import ru.hgd.sdlc.bootstrap.ApiBenchmarkCommandConfiguration;
import ru.hgd.sdlc.bootstrap.ApiBenchmarkReadConfiguration;
import ru.hgd.sdlc.bootstrap.ApiBenchmarkReportReadConfiguration;
import ru.hgd.sdlc.bootstrap.ApiDashboardConfiguration;
import ru.hgd.sdlc.bootstrap.ApiExternalAdapterConfiguration;
import ru.hgd.sdlc.bootstrap.ApiExternalGateCallbackConfiguration;
import ru.hgd.sdlc.bootstrap.ApiGateCommandConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunCreationConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunPreflightConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunPurgeConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunReadConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRunWorkspaceConfiguration;
import ru.hgd.sdlc.bootstrap.ApiRuntimeSettingsConfiguration;
import ru.hgd.sdlc.bootstrap.ApiSchedulerDomainConfiguration;
import ru.hgd.sdlc.bootstrap.ApiServerStateConfiguration;
import ru.hgd.sdlc.bootstrap.ApiWorkerDrainConfiguration;
import ru.hgd.sdlc.bootstrap.AuditStoreConfiguration;
import ru.hgd.sdlc.bootstrap.UserActivityConfiguration;
import ru.hgd.sdlc.bootstrap.UserActivityClusterConfiguration;
import ru.hgd.sdlc.bootstrap.UserActivityHttpConfiguration;
import ru.hgd.sdlc.bootstrap.UserActivityPersistenceConfiguration;
import ru.hgd.sdlc.bootstrap.UserActivitySecurityConfiguration;
import ru.hgd.sdlc.bootstrap.UserActivityStoreConfig;
import ru.hgd.sdlc.bootstrap.OwnedRunAdmissionConfiguration;
import ru.hgd.sdlc.bootstrap.RoleRunScheduleConfiguration;
import ru.hgd.sdlc.bootstrap.RunCreationConfiguration;
import ru.hgd.sdlc.bootstrap.UserActivityRestConfiguration;
import ru.hgd.sdlc.bootstrap.WebMvcConfig;
import ru.hgd.sdlc.bootstrap.analytics.AnalyticsMetricConfiguration;
import ru.hgd.sdlc.eventstream.EventStreamConfiguration;
import ru.hgd.sdlc.scheduler.SchedulerRuntimeConfiguration;

@Configuration(proxyBeanMethods = false)
@Import({
        WebMvcConfig.class, StrayAsyncDispatchInterceptor.class, WorkerHttpProtocolConfiguration.class,
        ApiAuthConfiguration.class, ApiUserTeamConfiguration.class,
        ApiProjectConfiguration.class, ApiFlowAuthoringConfiguration.class, ApiRuntimeSettingsConfiguration.class,
        ApiExternalAdapterConfiguration.class, ApiExternalGateCallbackConfiguration.class, WebhookController.class,
        OwnedRunAdmissionConfiguration.class, OwnedRunStopService.class, RunWorkerApplicationService.class,
        RunCreationConfiguration.class, ApiRunCreationConfiguration.class, ApiRunPreflightConfiguration.class,
        ApiRunReadConfiguration.class, ApiRunWorkspaceConfiguration.class, ApiRunPurgeConfiguration.class,
        ApiGateCommandConfiguration.class, ApiDebugContinuationConfiguration.class, ApiGateConversationRoutesConfiguration.class,
        ApiTakeoverConfiguration.class, ApiWorkerDrainConfiguration.class, ExternalApiAccess.class, ExternalRuntimeController.class,
        ExternalProjectController.class, ExternalProjectQuery.class, ExternalCatalogController.class, ExternalCatalogQuery.class,
        ApiAssistantConfiguration.class, ApiBenchmarkAuthoringConfiguration.class, ApiBenchmarkCommandConfiguration.class,
        ApiBenchmarkReadConfiguration.class, ApiBenchmarkReportReadConfiguration.class,
        AnalyticsMetricConfiguration.class, ApiDashboardConfiguration.class, ApiServerStateConfiguration.class,
        ApiObservabilityConfiguration.class, HealthController.class, AppVersionController.class, AppVersionService.class,
        RoleRunScheduleConfiguration.class, RunScheduleViews.class, RunScheduleController.class, RunScheduleRestMapper.class,
        SchedulerRuntimeConfiguration.class, ApiSchedulerDomainConfiguration.class, EventStreamConfiguration.class,
        UserActivityRestConfiguration.class, LoginFailureAdvice.class,
        // Журнал действий: подключение к его базе, сторона записи, хранилище, контекст запроса и фильтры
        // в цепочке безопасности. Импортирует только сборка API: у worker журнала в класспасе нет
        AuditStoreConfiguration.class, UserActivityConfiguration.class, UserActivityPersistenceConfiguration.class,
        UserActivityStoreConfig.class, UserActivitySecurityConfiguration.class, UserActivityHttpConfiguration.class,
        // настройки журнала между экземплярами Control Plane на PostgreSQL
        UserActivityClusterConfiguration.class
})
public class ApiModuleConfiguration {
}
