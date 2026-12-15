package ru.hgd.sdlc.bootstrap.worker;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.hgd.sdlc.adapters.externalgate.JdkExternalHttpTransport;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterSecretCleanupJob;
import ru.hgd.sdlc.adapters.externalgate.gitlab.GitLabExternalGateProvider;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;
import ru.hgd.sdlc.adapters.persistence.execution.FailureSnapshotRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedGateInputRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateDispatchRecoveryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateSecretRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateSecretStoreConfig;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesRepositoryImpl;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeStatusService;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpSessionResumeProperties;
import ru.hgd.sdlc.adapters.plugin.agent.usage.ClaudeTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.CodexTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.FallbackTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.GigacodeTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.QwenTokenUsageParser;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.TokenUsageTxService;
import ru.hgd.sdlc.application.execution.config.AiRetryContinuationProperties;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.service.AiNodeExecutionService;
import ru.hgd.sdlc.application.execution.service.AiClarificationAccessPolicy;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotTxService;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedAcpClarification;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputFiles;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState;
import ru.hgd.sdlc.application.execution.service.OwnedGateStopFinalization;
import ru.hgd.sdlc.application.execution.service.OwnedGateStopObservation;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.RunTerminalService;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.service.RuntimeExecutorSizing;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotGitService;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterRuntimeAccess;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRecovery;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateOpenTxService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTerminalDecisionService;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCallbackResolver;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateCompletionTxService;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWork;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.ExecutionSettingsRevisions;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.application.webhook.service.HookManagementService;
import ru.hgd.sdlc.bootstrap.WorkerBenchmarkExecutionConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerAssistantRuntimeConfiguration;
import ru.hgd.sdlc.bootstrap.CoreRuntimeSupportConfiguration;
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
import ru.hgd.sdlc.bootstrap.WorkerCatalogPublicationConfiguration;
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
import ru.hgd.sdlc.bootstrap.WorkerScheduleDispatchConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerWorkspacePreparationConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerWorkspaceFilesystemConfiguration;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.stream.Collectors;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Import({
        CoreRuntimeSupportConfiguration.class,
        WorkerAssistantRuntimeConfiguration.class,
        WorkerSystemJobs.class,
        WorkerProcessConfiguration.class,
        WorkerSettingsConfiguration.class,
        WorkerScheduleDispatchConfiguration.class,
        WorkerBenchmarkExecutionConfiguration.class,
        WorkerMetricSamplingConfiguration.class,
        WorkerObservabilityConfiguration.class,
        WorkerHttpConfiguration.class,
        WorkerCatalogPublicationConfiguration.class,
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
        AiNodeExecutionService.class,
        RunStepService.class,
        ProcessExecutionConfiguration.class,
        AcpProcessLauncher.class,
        AcpProcessManager.class,
        AcpRuntimeStatusService.class,
        AcpRuntimeAdapter.class,
        RuntimeExecutorSizing.class,
        AcpSessionResumeProperties.class,
        OwnedAcpProcessState.class,
        OwnedAcpAttemptStart.class,
        OwnedAcpClarification.class,
        AiClarificationGateService.class, AiClarificationAccessPolicy.class,
        ClaudeTokenUsageParser.class,
        CodexTokenUsageParser.class,
        FallbackTokenUsageParser.class,
        GigacodeTokenUsageParser.class,
        QwenTokenUsageParser.class,
        TokenUsageCaptureService.class,
        TokenUsageTxService.class,
        AiRetryContinuationProperties.class,
        AiClarificationPaths.class,
        ExternalGateDispatchRecovery.class,
        ExternalGateDispatchRecoveryRepositoryImpl.class,
        ExternalGateCallbackConfiguration.class,
        ExternalGateRequestParameterService.class,
        ExternalGateRunPreparation.class,
        ExternalGateOpenTxService.class,
        OwnedExternalGateWorker.class,
        OwnedExternalGateWork.class,
        OwnedExternalGateCallbackResolver.class,
        RevisitWorkspaceService.class,
        ExternalGateTerminalDecisionService.class,
        OwnedExternalGateCompletionTxService.class,
        ExternalGateSecretRepositoryImpl.class,
        ExternalGateSecretStoreConfig.class,
        ExternalAdapterRuntimeAccess.class,
        JdkExternalHttpTransport.class, ExternalAdapterConfigService.class,
        ExternalAdapterSecretCleanupJob.class,
        JenkinsExternalGateProvider.class,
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
        FailureSnapshotRepositoryImpl.class,
        FailureSnapshotService.class,
        FailureSnapshotTxService.class,
        FailureSnapshotGitService.class,
        DebugContinuationTxService.class,
        PublishPipelineTxService.class,
        RunPublishService.class,
        RunBranchSyncService.class,
        DebugWorkerEpochService.class,
        StepContextResolver.class,
        InstructionTemplateRenderer.class,
        ProjectPublicationTemplateService.class,
        ProjectPublicationTemplatesRepositoryImpl.class,
        WebhookPersistenceConfiguration.class,
        AfterCommitHookDispatcher.class,
        HookDispatchService.class,
        HookManagementService.class,
        AuditTxService.class,
        NodeExecutionTxService.class,
        RunNodeTransitionTxService.class,
        RunTerminalService.class,
        CheckpointService.class,
        RevisitWorkspaceService.class,
        RunGitCommandRunner.class,
        WorkspaceFs.class,
        RunWorkspacePaths.class,
        RunRepositoryWorkspaceService.class,
        RunWorkspaceBootstrap.class,
        WorkerWorkspacePreparationConfiguration.class,
        WorkerWorkspaceFilesystemConfiguration.class,
        WorkBranchService.class,
        RepositoryRulesBootstrapSection.class,
        SettingsNormalizer.class,
        AgentTemplateLoader.class,
        AgentWorkspaceSettings.class,
        RunGitReviewCore.class,
        GitOperationProperties.class,
        ProjectWorkspacePathResolver.class,
        ProducedArtifactPaths.class
})
public class WorkerModuleConfiguration {
    @Bean
    ExecutionSettingsRevisions executionSettingsRevisions(SettingsRepository settings) {
        return new ExecutionSettingsRevisions(settings);
    }

    @Bean
    AiNodeExecutionSettings aiNodeExecutionSettings(AcpProcessSettings process, AgentWorkspaceSettings workspace) {
        return new AiNodeExecutionSettings() {
            @Override
            public int getAiTimeoutSeconds() {
                return process.getAiTimeoutSeconds();
            }

            @Override
            public String getRuntimeCodingAgent() {
                return workspace.getRuntimeCodingAgent();
            }
        };
    }

    @Bean
    AcpProcessSettings acpProcessSettings(SettingsRepository settings, AgentWorkspaceSettings agents) {
        var execution = new WorkerExecutionSettings(settings::findById);
        return new AcpProcessSettings() {
            @Override
            public AcpCapacityLimits getAcpCapacityLimits() {
                return AcpCapacityLimits.fromSettings(settings.findAll());
            }

            @Override
            public int getAiTimeoutSeconds() {
                return execution.aiTimeoutSeconds();
            }

            @Override
            public String getRuntimeAgentLaunchCommand(String codingAgent) {
                return agents.getRuntimeAgentLaunchCommand(codingAgent);
            }
        };
    }

    @Bean
    RunGitIdentitySettings runGitIdentitySettings(SettingsRepository settings, SettingsNormalizer normalizer) {
        return () -> {
            var values = settings.findAll().stream()
                    .collect(Collectors.toMap(SystemSetting::getSettingKey, SystemSetting::getSettingValue));
            return new RunGitIdentitySettings.Identity(
                    normalizer.normalizeLocalGitUsername(values.get(RunGitIdentitySettings.USERNAME_KEY)),
                    normalizer.normalizeLocalGitEmail(values.get(RunGitIdentitySettings.EMAIL_KEY)));
        };
    }

    @Bean
    WorkspaceRootProvider workspaceRootProvider(WorkerRegistrationSession registration) {
        return registration::workspaceRoot;
    }
}
