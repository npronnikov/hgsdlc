package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.events.PostgresTransactionalNotifications;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.service.LocalAssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.service.AssistantChatProperties;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantConversationOwnership;
import ru.hgd.sdlc.application.assistant.service.AssistantOwnerRoutingBridge;
import ru.hgd.sdlc.application.execution.service.AssistantExecutionOwnerAccess;
import ru.hgd.sdlc.application.assistant.port.out.AssistantLocalEventSink;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;

@Configuration(proxyBeanMethods = false)
@Import({AssistantChatProperties.class, AssistantChatService.class, AssistantConversationOwnership.class, AssistantExecutionOwnerAccess.class, AssistantOwnerRoutingBridge.class,
        AssistantProposalService.class})
public class AssistantConversationConfiguration {
    @Bean
    AssistantEventPublisher assistantEventPublisher(JdbcTemplate jdbc, Environment environment,
            ObjectMapper mapper, ObjectProvider<AssistantLocalEventSink> localSink) {
        if (EventPublicationTopology.splitPostgres(jdbc, environment)) {
            var postgres = new PostgresTransactionalNotifications(jdbc, mapper);
            return (change, localWireData) -> postgres.publish(AssistantChangedEvent.CHANNEL, change);
        }
        // Historical isolated Worker fixtures have no subscriber transport.
        return new LocalAssistantEventPublisher(localSink.getIfAvailable(() -> (owner, event) -> {}));
    }
}
