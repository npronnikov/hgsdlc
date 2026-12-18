package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.port.out.GateAskSettings;
import ru.hgd.sdlc.application.settings.port.out.PromptLanguageSettings;

@Import({GateAskService.class, GateConversationAcpAdapter.class,
        GateReviewPolicyService.class, WorkerGateAskConfiguration.WorkerMutationAccess.class})
public class WorkerGateAskConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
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

    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
    @Import(GateAssistantMutationConfiguration.class)
    static class WorkerMutationAccess {
    }
}
