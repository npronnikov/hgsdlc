package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.auth.ApiKeyService;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.auth.oidc.OidcLoginJournal;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.AuditDeliveryReporter;
import ru.hgd.sdlc.application.useractivity.service.ComponentAvailabilityTracker;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;
import ru.hgd.sdlc.application.useractivity.service.RunAuditJournalBridge;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;
import ru.hgd.sdlc.application.useractivity.service.UserActivityIntegrityService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsCache;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsResolver;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.application.execution.service.RunFileEditService;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceQueryService;
import ru.hgd.sdlc.application.execution.service.WorkerOperatorDrain;
import ru.hgd.sdlc.application.execution.service.WorkerPlacementService;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.DebugContinuationGuard;
import ru.hgd.sdlc.application.execution.support.DebugPublishStopGuard;
import ru.hgd.sdlc.application.execution.support.GateAssigneePolicy;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobConfiguration;

@Configuration(proxyBeanMethods = false)
@Import({
        // Часы, идентичность и диск нужны обеим ролям и стороне записи журнала действий
        CoreRuntimeSupportConfiguration.class,
        SystemJobConfiguration.class,
        CorePersistenceConfiguration.class,
        BenchmarkOwnerReadQueriesConfiguration.class,
        ScmReadConfiguration.class,
        WorkerWriterFenceHealthIndicator.class,
        SecurityConfig.class,
        OidcAuthConfig.class,
        AuthService.class,
        ApiKeyService.class,
        OidcUserResolver.class,
        AuthorizationService.class,
        BenchGatePolicyService.class,
        RunWorkspaceQueryService.class,
        RunOwnerDataQueryService.class,
        RunFileEditService.class,
        RunUserFilePreparation.class,
        WorkerPlacementService.class,
        GateAssigneePolicy.class,
        HumanApprovalContract.class,
        JsonPayloads.class,
        DebugContinuationGuard.class,
        DebugPublishStopGuard.class,
        CurrentRunLineService.class,
        RunWorkflowLockService.class,
        WorkerOperatorDrain.class,
        GlobalExceptionHandler.class,
        ApiResponseBodyAdvice.class,
        AssistantNdjson.class,
        // Журнал действий, сторона записи: нужна и API (захват запросов), и worker (мост аудита запусков)
        UserActivityStoreConfig.class,
        AuditUserActivityProperties.class,
        ActivityDetailsSanitizer.class,
        UserActivitySettingsResolver.class,
        UserActivitySettingsCache.class,
        UserActivityWriter.class,
        UserActivityRecorder.class,
        AuditDeliveryReporter.class,
        ComponentAvailabilityTracker.class,
        RunAuditJournalBridge.class,
        IntegrationCallRecorder.class,
        UserActivityCleanupJob.class,
        UserActivityIntegrityService.class,
        OidcLoginJournal.class,
        ServletRequestContextAdapter.class,
        AccessDeniedRecorder.class
})
public class CoreModuleConfiguration {
}
