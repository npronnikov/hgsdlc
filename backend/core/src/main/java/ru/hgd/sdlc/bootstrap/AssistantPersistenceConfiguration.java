package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantChatMessageJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantChatMessageRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantProposalJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantProposalRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.GateConversationLinkJpaRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.GateChatStoreImpl;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationCleanupImpl;
import ru.hgd.sdlc.adapters.persistence.assistant.AssistantConversationOwnerStoreImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkspaceCleanupQueueImpl;

@Configuration(proxyBeanMethods = false)
@Import({AssistantConversationOwnerStoreImpl.class, AssistantConversationCleanupImpl.class,
        WorkspaceCleanupQueueImpl.class, GateChatStoreImpl.class})
public class AssistantPersistenceConfiguration {
    @Bean
    public AssistantConversationRepository assistantConversationRepository(
            AssistantConversationJpaRepository assistantConversationRepository,
            GateConversationLinkJpaRepository gateConversationLinkRepository
    ) {
        return new AssistantConversationRepositoryImpl(assistantConversationRepository, gateConversationLinkRepository);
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
