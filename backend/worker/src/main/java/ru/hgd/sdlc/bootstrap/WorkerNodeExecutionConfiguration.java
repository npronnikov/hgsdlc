package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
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
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.TokenUsageTxService;
import ru.hgd.sdlc.application.execution.config.AiRetryContinuationProperties;
import ru.hgd.sdlc.application.execution.service.AiClarificationAccessPolicy;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService;
import ru.hgd.sdlc.application.execution.service.AiNodeExecutionService;
import ru.hgd.sdlc.application.execution.service.NodeExecutionSupportService;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedAcpClarification;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState;
import ru.hgd.sdlc.application.execution.service.OwnedCommandNodeExecutionService;
import ru.hgd.sdlc.application.execution.service.OwnedStepTransitions;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.RunTerminalService;
import ru.hgd.sdlc.application.execution.service.RuntimeExecutorSizing;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.ArtifactMaterializer;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicyResolver;
import ru.hgd.sdlc.application.execution.support.DefaultExplicitExistsValidationStrategy;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.execution.support.KeepReworkExistsGlobValidationStrategy;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactValidationStrategySelector;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.support.RunArtifactCarryForwardService;
import ru.hgd.sdlc.application.execution.support.StepSummaryService;
import ru.hgd.sdlc.application.execution.support.StrictChangedGlobValidationStrategy;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;

@Import({
        OwnedCommandNodeExecutionService.class,
        NodeExecutionSupportService.class,
        ArtifactMaterializer.class,
        ArtifactPathResolver.class,
        ActiveArtifactVersionResolver.class,
        AttemptArtifactPolicyResolver.class,
        HumanInputArtifactResolver.class,
        ReworkAuditSourceResolver.class,
        RunArtifactCarryForwardService.class,
        StepSummaryService.class,
        ProducedArtifactValidationStrategySelector.class,
        DefaultExplicitExistsValidationStrategy.class,
        KeepReworkExistsGlobValidationStrategy.class,
        StrictChangedGlobValidationStrategy.class,
        JsonSchemaValidator.class,
        AiNodeExecutionService.class,
        RunStepService.class,
        OwnedStepTransitions.class,
        AcpProcessLauncher.class,
        AcpProcessManager.class,
        AcpRuntimeStatusService.class,
        AcpRuntimeAdapter.class,
        RuntimeExecutorSizing.class,
        AcpSessionResumeProperties.class,
        OwnedAcpProcessState.class,
        OwnedAcpAttemptStart.class,
        OwnedAcpClarification.class,
        AiClarificationGateService.class,
        AiClarificationAccessPolicy.class,
        ClaudeTokenUsageParser.class,
        CodexTokenUsageParser.class,
        FallbackTokenUsageParser.class,
        GigacodeTokenUsageParser.class,
        QwenTokenUsageParser.class,
        TokenUsageCaptureService.class,
        TokenUsageTxService.class,
        AiRetryContinuationProperties.class,
        AiClarificationPaths.class,
        NodeExecutionTxService.class,
        RunNodeTransitionTxService.class,
        RunTerminalService.class,
        ProducedArtifactPaths.class
})
public class WorkerNodeExecutionConfiguration {
}
