package ru.hgd.sdlc.bootstrap;

import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantCleanupQueueBridge;
import ru.hgd.sdlc.adapters.persistence.execution.GateChatStoreImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantGateConversationBridge;
import ru.hgd.sdlc.application.assistant.port.in.GateConversationRecords;
import ru.hgd.sdlc.application.assistant.port.out.AssistantGateLinks;
import ru.hgd.sdlc.application.execution.port.in.GateConversationLinkCleanup;
import ru.hgd.sdlc.application.execution.port.out.GateConversationAccess;
import ru.hgd.sdlc.adapters.persistence.execution.WorkspaceCleanupQueueImpl;

/** Composition facade retaining the existing role and fixture imports. */
@Configuration(proxyBeanMethods = false)
@Import({ru.hgd.sdlc.bootstrap.assistant.AssistantOwnedPersistenceConfiguration.class,
        WorkspaceCleanupQueueImpl.class, GateChatStoreImpl.class, AssistantCleanupQueueBridge.class})
public class AssistantPersistenceConfiguration {
    @Bean
    GateConversationAccess gateConversationAccess(GateConversationRecords records, JdbcTemplate jdbc, EntityManager entityManager) {
        return new AssistantGateConversationBridge(records, jdbc, entityManager);
    }

    @Bean
    AssistantGateLinks assistantGateLinks(GateConversationLinkCleanup cleanup) {
        return cleanup::deleteByConversationId;
    }
}
