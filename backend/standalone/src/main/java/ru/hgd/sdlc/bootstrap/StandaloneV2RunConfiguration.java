package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.GateConversationActions;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.port.in.RunContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.RoutedRunContinuation;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRunControlService;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.bootstrap.api.ApiDebugContinuationConfiguration;
import ru.hgd.sdlc.bootstrap.api.ApiGateConversationRoutesConfiguration;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;
import java.util.function.Consumer;

@Conditional(WorkerExecutionMode.V2Schema.class)
@Import({WorkerAssistantWorkspaceConfiguration.class, ApiGateConversationRoutesConfiguration.class,
        ApiDebugContinuationConfiguration.class, RoleRunScheduleConfiguration.class})
class StandaloneV2RunConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "standalone", matchIfMissing = true)
    GateConversationActions localGateConversation(GateAskService asks) {
        return new GateConversationActions() {
            @Override
            public GateAskResult askGate(UUID runId, UUID gateId, GateAskCommand command,
                    String authorization, User actor) {
                return asks.ask(runId, gateId, command, authorization, actor);
            }

            @Override
            public void streamGateAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization,
                    User actor, Consumer<GateAskStreamEvent> events) {
                asks.streamAsk(runId, gateId, command, authorization, actor, events);
            }

            @Override
            public GateChatModelStateResult getGateChatModelState(UUID runId, UUID gateId, String sessionId,
                    String authorization) {
                return asks.getChatModelState(runId, gateId, sessionId, authorization);
            }
        };
    }

    @Bean
    @Conditional(ApiAuthConfiguration.PublicHttpRole.class)
    RunContinuationUseCase runContinuation(AuthorizationService authorization, RunOwnerLifecycle owner,
            ActivityRequestContextPort requestContext) {
        return new RoutedRunContinuation(authorization, owner, requestContext);
    }

    @Bean
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "standalone", matchIfMissing = true)
    RunOwnerLifecycle localRunOwnerLifecycle(WorkerRegistrationSession registration, RunWorkerQueueRepository queue,
            WorkerRunControlService controls) {
        return new LocalRunOwnerLifecycle(registration, queue, controls);
    }
}
