package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;

import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.port.in.GateConversationUseCase;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.domain.auth.User;
import java.util.UUID;
import java.util.function.Consumer;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Import({WorkerRunAccess.class, WorkerGateConversationController.class})
public class WorkerGateConversationConfiguration {
    @Bean
    GateConversationUseCase workerGateConversation(GateAskService asks) {
        return new GateConversationUseCase() {
            @Override
            public GateAskResult askGate(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor) {
                return asks.ask(runId, gateId, command, authorization, actor);
            }

            @Override
            public void streamGateAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
                    Consumer<GateAskStreamEvent> events) {
                asks.streamAsk(runId, gateId, command, authorization, actor, events);
            }

            @Override
            public GatePromptPreview preview(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor) {
                return asks.preview(runId, gateId, command, actor);
            }

            @Override
            public GateChatModelStateResult getGateChatModelState(UUID runId, UUID gateId, String authorization, User actor) {
                return asks.getChatModelState(runId, gateId, actor);
            }
        };
    }
}
