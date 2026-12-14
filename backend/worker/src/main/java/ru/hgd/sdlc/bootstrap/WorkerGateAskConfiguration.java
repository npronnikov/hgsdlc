package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.port.out.GateAskSettings;
import ru.hgd.sdlc.application.settings.port.out.PromptLanguageSettings;
import ru.hgd.sdlc.domain.shared.NotFoundException;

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
}
