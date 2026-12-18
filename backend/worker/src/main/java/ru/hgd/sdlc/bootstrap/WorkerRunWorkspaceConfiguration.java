package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.NodeLogService;
import ru.hgd.sdlc.application.execution.service.RunArtifactContentService;
import ru.hgd.sdlc.application.execution.service.RunCodeEditService;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
@Import({RunCodeViewService.class, RunCodeEditService.class,
        NodeLogService.class, RunArtifactContentService.class, RunPrStateService.class,
        RunUserFileService.class, WorkerGateReviewConfiguration.class})
public class WorkerRunWorkspaceConfiguration {
}
