package ru.hgd.sdlc.bootstrap.worker;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.externalgate.JdkExternalHttpTransport;
import ru.hgd.sdlc.adapters.externalgate.gitlab.GitLabExternalGateProvider;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedGateInputRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateDispatchRecoveryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateSecretRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateSecretStoreConfig;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotTxService;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputFiles;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState;
import ru.hgd.sdlc.application.execution.service.OwnedGateStopFinalization;
import ru.hgd.sdlc.application.execution.service.OwnedGateStopObservation;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotGitService;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterRuntimeAccess;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRecovery;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateOpenTxService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTerminalDecisionService;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCallbackResolver;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCompletionTxService;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWork;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.bootstrap.WorkerBenchmarkExecutionConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerAssistantRuntimeConfiguration;
import ru.hgd.sdlc.bootstrap.ExternalGateCallbackConfiguration;
import ru.hgd.sdlc.bootstrap.OwnedRunRecoveryConfiguration;
import ru.hgd.sdlc.bootstrap.OwnedRunStopCompletionConfiguration;
import ru.hgd.sdlc.bootstrap.ProcessExecutionConfiguration;
import ru.hgd.sdlc.bootstrap.WebhookPersistenceConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerOwnedDispatchConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerRuntimeTimersConfiguration;
import ru.hgd.sdlc.bootstrap.RunModelCatalogConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerAgentStrategyConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerGateDecisionPreparationConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerGateInputConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerGateContextConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerGateApprovalCommitConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerHumanGateOpeningConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerMcpConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerMetricSamplingConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerModelCatalogConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerNodeExecutionConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerObservabilityConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerSettingsConfiguration;
import ru.hgd.sdlc.bootstrap.RunCreationConfiguration;
import ru.hgd.sdlc.bootstrap.OwnedRunAdmissionConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerWorkspacePreparationConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerRunWorkspaceConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerRunLifecycleConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerGateAskConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerTakeoverConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerDebugContinuationConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerBenchmarkReadConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerWakeConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerObservabilityHttpConfiguration;

@Configuration(proxyBeanMethods = false)
@Import({
        ru.hgd.sdlc.bootstrap.analytics.AnalyticsMetricConfiguration.class,
        WorkerAssistantRuntimeConfiguration.class,
        WorkerSystemJobs.class, ru.hgd.sdlc.bootstrap.scheduler.WorkerSchedulerConfiguration.class,
        WorkerProcessConfiguration.class,
        WorkerSettingsConfiguration.class,
        RunCreationConfiguration.class, OwnedRunAdmissionConfiguration.class,
        WorkerBenchmarkExecutionConfiguration.class,
        WorkerMetricSamplingConfiguration.class,
        WorkerObservabilityConfiguration.class, WorkerObservabilityHttpConfiguration.class,
        WorkerRunWorkspaceConfiguration.class, WorkerRunLifecycleConfiguration.class,
        WorkerGateAskConfiguration.class, WorkerTakeoverConfiguration.class, WorkerDebugContinuationConfiguration.class,
        WorkerBenchmarkReadConfiguration.class, WorkerWakeConfiguration.class,
        WorkerNodeExecutionConfiguration.class,
        WorkerHumanGateOpeningConfiguration.class,
        WorkerMcpConfiguration.class,
        WorkerAgentStrategyConfiguration.class,
        WorkerGateInputConfiguration.class,
        WorkerGateContextConfiguration.class,
        WorkerGateDecisionPreparationConfiguration.class,
        WorkerGateApprovalCommitConfiguration.class,
        RunModelCatalogConfiguration.class,
        WorkerModelCatalogConfiguration.class,
        ProcessExecutionConfiguration.class,
        ExternalGateDispatchRecovery.class,
        ExternalGateDispatchRecoveryRepositoryImpl.class,
        ExternalGateCallbackConfiguration.class,
        ExternalGateRunPreparation.class,
        ExternalGateOpenTxService.class,
        OwnedExternalGateWorker.class,
        OwnedExternalGateWork.class,
        OwnedExternalGateCallbackResolver.class,
        ExternalGateTerminalDecisionService.class,
        OwnedExternalGateCompletionTxService.class,
        ExternalGateSecretRepositoryImpl.class,
        ExternalGateSecretStoreConfig.class,
        ExternalAdapterRuntimeAccess.class,
        JdkExternalHttpTransport.class,
        GitLabExternalGateProvider.class,
        OwnedBenchmarkShutdownRepository.class,
        OwnedRunStopService.class,
        OwnedRunStopCompletionConfiguration.class,
        OwnedGateInputRepositoryImpl.class,
        OwnedGateInputState.class,
        OwnedGateInputFiles.class,
        OwnedGateStopFinalization.class,
        OwnedGateStopObservation.class,
        RunWorkerApplicationService.class,
        OwnedRunRecoveryConfiguration.class,
        OwnedRunStartupRecovery.class,
        WorkerOwnedDispatchConfiguration.class,
        WorkerRuntimeTimersConfiguration.class,
        FailureSnapshotService.class,
        FailureSnapshotTxService.class,
        FailureSnapshotGitService.class,
        WebhookPersistenceConfiguration.class,
        AfterCommitHookDispatcher.class,
        HookDispatchService.class,
        WorkerWorkspacePreparationConfiguration.class
})
public class WorkerModuleConfiguration {
}
