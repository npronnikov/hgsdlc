package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkJudgeLogController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkSourceController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunOwnerDataController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceWriteController;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedRunCreationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkerQueueRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalAdapterConfigRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExchangeRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExecutionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.OwnedExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.RunExternalGateBindingRepositoryImpl;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantController;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantProposalController;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantStreamController;
import ru.hgd.sdlc.adapters.rest.auth.AuthConfigController;
import ru.hgd.sdlc.adapters.rest.auth.AuthController;
import ru.hgd.sdlc.adapters.rest.auth.AuthRestMapper;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkCaseCommandController;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkJudgeLogController;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkReportReadController;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkRunReadController;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateCallbackController;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateRunController;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRetry;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController;
import ru.hgd.sdlc.adapters.rest.runtime.RunOwnerDataController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceWriteController;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeMonitoringController;
import ru.hgd.sdlc.adapters.rest.settings.AppLogsController;
import ru.hgd.sdlc.adapters.rest.runtime.ServerStateController;
import ru.hgd.sdlc.adapters.rest.runtime.WorkerDrainController;
import ru.hgd.sdlc.application.auth.ApiKeyService;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.auth.RoleCatalogService;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.service.NodeLogService;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.application.execution.service.WorkerOperatorDrain;
import ru.hgd.sdlc.application.execution.service.WorkerPlacementService;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackTokenService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.application.publication.BitbucketCloudScmApiClient;
import ru.hgd.sdlc.application.publication.BitbucketScmApiClient;
import ru.hgd.sdlc.application.publication.GitVerseScmApiClient;
import ru.hgd.sdlc.application.publication.GithubScmApiClient;
import ru.hgd.sdlc.application.publication.GitlabScmApiClient;
import ru.hgd.sdlc.application.publication.ScmApiClientRouter;
import ru.hgd.sdlc.application.publication.ScmProviderProperties;
import ru.hgd.sdlc.application.publication.SourceControlScmApiClient;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGatePreflightController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunLifecycleController;
import ru.hgd.sdlc.adapters.rest.runtime.FailureSnapshotController;
import ru.hgd.sdlc.adapters.rest.runtime.RunCancellationController;
import ru.hgd.sdlc.adapters.rest.runtime.RunContinuationController;
import ru.hgd.sdlc.adapters.rest.runtime.RunMcpPreflightController;
import ru.hgd.sdlc.adapters.rest.runtime.RunModelPreflightController;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController;
import ru.hgd.sdlc.adapters.rest.runtime.GateCommandController;
import ru.hgd.sdlc.bootstrap.api.ApiFlowAuthoringConfiguration;
import ru.hgd.sdlc.bootstrap.api.ApiModuleConfiguration;
import ru.hgd.sdlc.bootstrap.worker.WorkerHttpConfiguration;
import ru.hgd.sdlc.bootstrap.worker.WorkerModuleConfiguration;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;

@SpringBootApplication
@ComponentScan(basePackages = "ru.hgd.sdlc", excludeFilters = {
        @ComponentScan.Filter(type = FilterType.CUSTOM,
                classes = {TypeExcludeFilter.class, AutoConfigurationExcludeFilter.class, ApplicationRoleComponentFilter.class}),
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                classes = {
                        ApiGateCommandConfiguration.class, GateCommandController.class,
                        ApiApplication.class, ApiModuleConfiguration.class, ApiFlowAuthoringConfiguration.class,
                        CoreModuleConfiguration.class, ScmReadConfiguration.class,
                        WorkerApplication.class, WorkerModuleConfiguration.class, WorkerHttpConfiguration.class,
                        WorkerGateContextConfiguration.class, WorkerGateContextController.class,
                        WorkerOwnedDispatchConfiguration.class, WorkerRuntimeTimersConfiguration.class,
                        OwnedRunAdmissionConfiguration.class, CoreIdempotencyConfiguration.class,
                        RunCreationConfiguration.class, WorkerPlacementService.class,
                        BitbucketCloudScmApiClient.class, BitbucketScmApiClient.class, GitVerseScmApiClient.class,
                        GithubScmApiClient.class, GitlabScmApiClient.class, ScmApiClientRouter.class,
                        ScmProviderProperties.class, SourceControlScmApiClient.class,
                        CorePersistenceConfiguration.class, WorkerSchemaRuntimeConfiguration.class,
                        WorkerOperatorDrain.class, ApiWorkerDrainConfiguration.class, WorkerDrainController.class,
                        RunWorkerQueueRepositoryImpl.class, WorkerRegistryRepositoryImpl.class,
                        OwnedRunCreationRepositoryImpl.class,
                        WorkerWriterFenceHealthIndicator.class,
                        SecurityConfig.class, OidcAuthConfig.class, AuthService.class, ApiKeyService.class,
                        OidcUserResolver.class, AuthorizationService.class, BenchGatePolicyService.class,
                        GlobalExceptionHandler.class, ApiResponseBodyAdvice.class,
                        ApiAuthConfiguration.class, AuthConfigController.class, AuthController.class,
                        AuthRestMapper.class, RoleCatalogService.class,
                        ApiRunCreationConfiguration.class, RunCreationController.class,
                        ApiRunPreflightConfiguration.class, RunModelPreflightController.class,
                        RunMcpPreflightController.class, ExternalGatePreflightController.class,
                        ApiRunReadConfiguration.class, RuntimeController.class, RunCancellationController.class, FailureSnapshotController.class,
                        RunContinuationController.class, WorkerRunLifecycleController.class,
                        WorkerRunLifecycleConfiguration.class,
                        ApiServerStateConfiguration.class, ServerStateController.class, RuntimeMonitoringController.class,
                        AppLogsController.class,
                        ApiRunWorkspaceConfiguration.class, WorkerOwnerReadConfiguration.class,
                        RunWorkspaceReadController.class, RunWorkspaceWriteController.class, RunOwnerDataController.class,
                        WorkerRunWorkspaceConfiguration.class, WorkerWakeConfiguration.class,
                        WorkerRunWorkspaceReadController.class,
                        WorkerRunWorkspaceWriteController.class,
                        WorkerRunAccess.class, WorkerRunOwnerDataController.class, RunCodeViewService.class, NodeLogService.class,
                        RunPrStateService.class, WorkerGateReviewConfiguration.class, GitReviewService.class,
                        ActiveArtifactVersionResolver.class, GateDecisionPolicyService.class, RunScopeSnapshotService.class,
                        RunGitCommandRunner.class, ScmGitAuthService.class, ArtifactPathResolver.class, CurrentRunLineService.class,
                        ApiAssistantConfiguration.class, AssistantController.class, AssistantProposalController.class, AssistantStreamController.class,
                        WorkerAssistantConversationClient.class, WorkerAssistantExecutionConfiguration.class,
                        WorkerAssistantRuntimeConfiguration.class,
                        WorkerAssistantConversationController.class,
                        ApiGateConversationConfiguration.class, WorkerGateConversationConfiguration.class,
                        WorkerGateConversationClient.class, WorkerGateConversationController.class,
                        BenchmarkOwnerReadQueriesConfiguration.class, ApiBenchmarkReadConfiguration.class,
                        WorkerBenchmarkReadConfiguration.class, BenchmarkJudgeLogController.class,
                        ApiBenchmarkReportReadConfiguration.class,
                        BenchmarkRunReadController.class, BenchmarkReportReadController.class,
                        BenchmarkCaseCommandController.class,
                        WorkerBenchmarkJudgeLogController.class, WorkerBenchmarkSourceController.class,
                        ApiExternalGateCallbackConfiguration.class, ExternalGateCallbackController.class,
                        ExternalGateRunController.class, ExternalGateDispatchRetry.class,
                        ExternalGateCallbackConfiguration.class, ExternalGateCallbackService.class,
                        ExternalGateExchangeJournal.class, ExternalGateProperties.class,
                        ExternalGateCallbackTokenService.class, ExternalGateProviderRegistry.class,
                        ExternalGateExecutionRepositoryImpl.class, ExternalGateExchangeRepositoryImpl.class,
                        ExternalGateCallbackRepositoryImpl.class, OwnedExternalGateCallbackRepositoryImpl.class,
                        RunExternalGateBindingRepositoryImpl.class, ExternalAdapterConfigRepositoryImpl.class
                })
})
@Import({CoreModuleConfiguration.class, OwnedRunAdmissionConfiguration.class, RunCreationConfiguration.class,
        RunModelCatalogConfiguration.class,
        ApiAuthConfiguration.class,
        ApiRunCreationConfiguration.class, ApiRunPreflightConfiguration.class,
        ApiRunReadConfiguration.class, ApiRunWorkspaceConfiguration.class,
        ApiServerStateConfiguration.class,
        WorkerRunWorkspaceConfiguration.class, WorkerRunLifecycleConfiguration.class, WorkerGateReviewConfiguration.class,
        WorkerWakeConfiguration.class, ApiWorkerDrainConfiguration.class,
        ApiAssistantConfiguration.class, WorkerAssistantExecutionConfiguration.class,
        ApiGateConversationConfiguration.class, WorkerGateConversationConfiguration.class,
        ApiBenchmarkReadConfiguration.class, ApiBenchmarkReportReadConfiguration.class, WorkerBenchmarkReadConfiguration.class,
        ApiExternalGateCallbackConfiguration.class, ExternalGateCallbackConfiguration.class, ExternalGateDispatchRetry.class})
public class HgdSdlcApplication {
    public static void main(String[] args) {
        var arguments = new DefaultApplicationArguments(args);
        if (WorkerSchemaMigration.requested(arguments)) {
            WorkerSchemaMigration.run(arguments);
            return;
        }
        SpringApplication.run(HgdSdlcApplication.class, args);
    }
}
