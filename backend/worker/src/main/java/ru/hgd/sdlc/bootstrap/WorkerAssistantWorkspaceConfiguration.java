package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import ru.hgd.sdlc.application.execution.port.in.AssistantRunWorkspaceContext;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.domain.auth.User;
import java.util.UUID;

public class WorkerAssistantWorkspaceConfiguration {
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
