package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.in.GateConversationUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.port.out.GateAskSettings;
import ru.hgd.sdlc.application.settings.port.out.PromptLanguageSettings;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.UUID;
import java.util.function.Consumer;

@Import({WorkerGateConversationConfiguration.class, GateAskService.class, GateConversationAcpAdapter.class,
        GateReviewPolicyService.class})
public class WorkerGateAskConfiguration {
    @Bean
    GateAskSettings gateAskSettings(PromptLanguageSettings language, AgentWorkspaceSettings agents) {
        return new GateAskSettings() {
            @Override
            public String getPromptLanguage() {
                return language.getPromptLanguage();
            }

            @Override
            public String getRuntimeCodingAgent() {
                return agents.getRuntimeCodingAgent();
            }
        };
    }

    @Bean
    GateAssistantMutationAccess workerGateAssistantAccess(ExecutionGateInstanceRepository gates, GateReviewPolicyService policy) {
        return (id, actor) -> {
            var gate = gates.findById(id).orElseThrow(() -> new NotFoundException("Gate not found: " + id));
            policy.requireAssistantMutationAccess(gate, actor);
        };
    }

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
            public GateChatModelStateResult getGateChatModelState(UUID gateId, String sessionId) {
                return asks.getChatModelState(gateId, sessionId);
            }
        };
    }
}
