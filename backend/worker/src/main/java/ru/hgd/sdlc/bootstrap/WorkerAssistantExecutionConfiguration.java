package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotatedTypeMetadata;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationController;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalText;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnArtifacts;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnExecution;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnAuthorization;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

import java.util.Optional;

@Configuration(proxyBeanMethods = false)
@Import(WorkerAssistantConversationController.class)
@Conditional(WorkerAssistantExecutionConfiguration.LocalExecution.class)
public class WorkerAssistantExecutionConfiguration {
    @Bean
    AssistantTurnAuthorization assistantTurnAuthorization() {
        return IdentityAuthorization::canViewAppLogs;
    }

    @Bean
    AssistantTurnExecution assistantTurnExecution(AssistantAcpPort acp, AssistantTurnHistory history,
            AssistantStreamHandler stream, AssistantTurnAuthorization authorization, Optional<AssistantTurnArtifacts> artifacts) {
        return new AssistantTurnExecution(acp, history, stream, authorization, artifacts.orElse(null));
    }

    @Bean
    AssistantStreamHandler assistantStreamHandler(AssistantNdjson ndjson, AssistantTurnHistory history,
            AssistantProposalText proposals) {
        return new AssistantStreamHandler(ndjson, history, proposals);
    }

    static final class LocalExecution implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var environment = context.getEnvironment();
            return ApplicationRole.read(environment) != ApplicationRole.API
                    || !WorkerExecutionMode.from(environment).schemaV2();
        }
    }
}
