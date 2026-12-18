package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.auth.ApiKeyService;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.authz.AuthorizationService;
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
import ru.hgd.sdlc.bootstrap.identity.WorkerIdentityReadConfiguration;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobConfiguration;
import ru.hgd.sdlc.bootstrap.scheduling.SchedulerReceiverConfiguration;

@Configuration(proxyBeanMethods = false)
@Import({
        RuntimeSupportConfiguration.class,
        SystemJobConfiguration.class,
        SchedulerReceiverConfiguration.class,
        RuntimePersistenceConfiguration.class,
        ru.hgd.sdlc.bootstrap.analytics.WorkerMetricBindingsConfiguration.class,
        ru.hgd.sdlc.bootstrap.notifications.NotificationContextAdapter.class,
        BenchmarkOwnerReadQueriesConfiguration.class,
        ScmReadConfiguration.class,
        WorkerWriterFenceHealthIndicator.class,
        SecurityConfig.class,
        OidcAuthConfig.class,
        WorkerIdentityReadConfiguration.class,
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
        AssistantNdjson.class
})
public class RuntimeCompositionConfiguration {
}
