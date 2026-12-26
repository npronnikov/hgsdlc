package ru.hgd.sdlc.bootstrap;

import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;
import ru.hgd.sdlc.application.settings.AgentProjectSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.NodeLogService;
import ru.hgd.sdlc.application.execution.service.RunArtifactContentService;
import ru.hgd.sdlc.application.execution.service.RunCodeEditService;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.execution.support.VisualGateProofInvalidation;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
@Import({RunCodeViewService.class, RunCodeEditService.class, VisualGateProofInvalidation.class,
        NodeLogService.class, RunArtifactContentService.class, RunPrStateService.class,
        RunUserFileService.class, WorkerGateReviewConfiguration.class})
public class WorkerRunWorkspaceConfiguration {
    @Bean
    AgentProjectSettings agentProjectSettings(AgentProfile profile) {
        return agent -> {
            var settings = profile.settings(agent);
            return settings == null ? null : settings.toString();
        };
    }
}
