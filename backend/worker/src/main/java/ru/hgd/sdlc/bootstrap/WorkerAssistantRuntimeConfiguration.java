package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.application.applogs.config.AppLogsProperties;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.service.AssistantModelCatalog;
import ru.hgd.sdlc.application.assistant.service.AssistantPageContextService;
import ru.hgd.sdlc.application.assistant.service.AssistantPromptBuilder;
import ru.hgd.sdlc.application.assistant.service.PromptAssembler;
import ru.hgd.sdlc.application.assistant.service.RunContextFetcher;
import ru.hgd.sdlc.application.assistant.service.WorkerAssistantSessionSettings;
import ru.hgd.sdlc.application.execution.port.in.AssistantRunWorkspaceContext;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.service.RunLaunchParamsService;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.execution.service.RunReadQueryService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@Import({AssistantConversationConfiguration.class, WorkerAssistantExecutionConfiguration.class,
        WorkerAssistantCleanupConfiguration.class,
        AssistantAcpAdapter.class, AssistantAcpSessionStore.class, WorkerAssistantSessionSettings.class,
        AssistantModelCatalog.class, AssistantPromptBuilder.class, PromptAssembler.class,
        RunContextFetcher.class, AssistantPageContextService.class, AppLogTailService.class, AppLogsProperties.class,
        RunLaunchDataConfiguration.class, RunReadQueryService.class, RunLaunchParamsService.class})
public class WorkerAssistantRuntimeConfiguration {
    @Bean
    AssistantRunWorkspaceContext assistantRunWorkspaceContext(RunOwnerDataQueryService owner) {
        return new AssistantRunWorkspaceContext() {
            @Override
            public GateChangesResult findGateChanges(UUID gateId, User user) {
                return owner.findGateChanges(gateId, user);
            }

            @Override
            public NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset) {
                return owner.findNodeLog(runId, nodeExecutionId, offset, NodeLogSource.STDOUT);
            }
        };
    }
}
