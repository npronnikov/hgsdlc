package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.FlowSnapshotPathNormalizer;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.support.RunRepositorySelectionService;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;

@Import({McpRunSnapshotService.class, AiInstructionEnvVarScanner.class, CreateRunValidator.class,
        FlowSnapshotPathNormalizer.class, MultirepoFlowPathService.class, RunRepositorySelectionService.class,
        ScmProviderUsageService.class})
public class OrchestrationRunLaunchConfiguration {
}
