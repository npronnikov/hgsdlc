package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.GateConversationController;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.GateConversationActions;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerGateConversation;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.bootstrap.ApiGateConversationConfiguration;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;
import java.util.function.Consumer;

@Import({ApiGateConversationConfiguration.class, GateConversationController.class})
class ApiGateConversationRoutesConfiguration {
    @Bean
    GateConversationActions routedGateConversation(RunOwnerGateConversation owner) {
        return new GateConversationActions() {
            @Override
            public GateAskResult askGate(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor) {
                return owner.ask(runId, gateId, command, authorization);
            }

            @Override
            public void streamGateAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
                    Consumer<GateAskStreamEvent> events) {
                owner.streamAsk(runId, gateId, command, authorization, events);
            }

            @Override
            public GateChatModelStateResult getGateChatModelState(UUID runId, UUID gateId, String sessionId, String authorization) {
                return owner.models(runId, gateId, sessionId, authorization);
            }
        };
    }
}
