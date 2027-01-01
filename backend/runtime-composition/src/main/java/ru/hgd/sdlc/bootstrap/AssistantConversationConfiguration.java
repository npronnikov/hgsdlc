package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantPageAccessBridge;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.events.PostgresTransactionalNotifications;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatRetentionPolicy;
import ru.hgd.sdlc.application.assistant.service.LocalAssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.service.AssistantOwnerRoutingBridge;
import ru.hgd.sdlc.application.assistant.port.out.AssistantLocalEventSink;
import ru.hgd.sdlc.bootstrap.assistant.AssistantOwnedConversationConfiguration;
import ru.hgd.sdlc.application.settings.OperationalSettingsReader;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

@Configuration(proxyBeanMethods = false)
@Import({AssistantOwnedConversationConfiguration.class, AssistantExecutionOwnerConfiguration.class,
        AssistantOwnerRoutingBridge.class, AssistantPageAccessBridge.class})
public class AssistantConversationConfiguration {
    @Bean
    AssistantChatRetentionPolicy assistantChatRetentionPolicy(WorkerSettingQueries settings, SettingsNormalizer normalizer) {
        return new OperationalSettingsReader(settings, normalizer)::getAssistantChatRetentionDays;
    }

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
