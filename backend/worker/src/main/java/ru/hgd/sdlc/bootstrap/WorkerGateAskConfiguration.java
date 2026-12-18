package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.port.out.GateAskSettings;
import ru.hgd.sdlc.application.settings.port.out.PromptLanguageSettings;

@Import({WorkerGateConversationConfiguration.class, GateAskService.class, GateConversationAcpAdapter.class,
        GateReviewPolicyService.class, GateAssistantMutationConfiguration.class})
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

}
