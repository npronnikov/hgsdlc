package ru.hgd.sdlc.bootstrap.assistant;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantChatMessageJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.JdbcAssistantAgentSessions;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantChatMessageRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantProposalJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantProposalRepositoryImpl;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationCleanup;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationCleanupImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationOwnerStoreImpl;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantGateConversationRecords;
import ru.hgd.sdlc.application.assistant.port.in.GateConversationRecords;
import ru.hgd.sdlc.application.assistant.port.out.AssistantGateLinks;

@Configuration(proxyBeanMethods = false)
@Import({JdbcAssistantAgentSessions.class, AssistantConversationOwnerStoreImpl.class, AssistantConversationCleanupImpl.class})
public class AssistantOwnedPersistenceConfiguration {
    @Bean
    GateConversationRecords gateConversationRecords(AssistantConversationRepository conversations,
            AssistantChatMessageRepository messages, JdbcTemplate jdbc) {
        return new AssistantGateConversationRecords(conversations, messages, jdbc);
    }

    @Bean
    public AssistantConversationRepository assistantConversationRepository(
            AssistantConversationJpaRepository assistantConversationRepository,
            AssistantGateLinks gateConversationLinkRepository, AssistantConversationCleanup cleanup
    ) {
        return new AssistantConversationRepositoryImpl(assistantConversationRepository, gateConversationLinkRepository, cleanup);
    }

    @Bean
    public AssistantChatMessageRepository assistantChatMessageRepository(
            AssistantChatMessageJpaRepository assistantChatMessageRepository
    ) {
        return new AssistantChatMessageRepositoryImpl(assistantChatMessageRepository);
    }

    @Bean
    public AssistantProposalRepository assistantProposalRepository(
            AssistantProposalJpaRepository assistantProposalJpaRepository
    ) {
        return new AssistantProposalRepositoryImpl(assistantProposalJpaRepository);
    }
}
