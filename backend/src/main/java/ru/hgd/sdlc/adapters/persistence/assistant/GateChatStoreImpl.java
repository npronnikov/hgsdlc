package ru.hgd.sdlc.adapters.persistence.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.execution.GateConversationLink;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// Bridges the execution GateChatStore contract onto assistant conversation/message tables.
@Repository
@Transactional
@RequiredArgsConstructor
public class GateChatStoreImpl implements GateChatStore {

    private static final String GATE_CHAT_TITLE = "Gate chat";

    private final GateConversationLinkJpaRepository linkRepository;
    private final AssistantConversationRepository conversationRepository;
    private final AssistantChatMessageRepository messageRepository;

    @Override
    public UUID resolveOrCreateConversation(UUID gateId, UUID ownerUserId) {
        Optional<GateConversationLink> existingLinkToGate = linkRepository.findByGateId(gateId);
        if (existingLinkToGate.isPresent()) {
            UUID conversationId = existingLinkToGate.get().getConversationId();
            boolean isNotDeleted = conversationRepository.findById(conversationId).isPresent();
            if (isNotDeleted) {
                return conversationId;
            }
            linkRepository.delete(existingLinkToGate.get());
            linkRepository.flush();
        }
        Instant now = Instant.now();
        AssistantConversationEntity conversation = conversationRepository.save(
                AssistantConversationEntity.builder()
                        .id(UUID.randomUUID())
                        .ownerUserId(ownerUserId)
                        .title(GATE_CHAT_TITLE)
                        .conversationKind(ConversationKind.GATE)
                        .createdAt(now)
                        .updatedAt(now)
                        .build());
        linkRepository.save(GateConversationLink.builder()
                .gateId(gateId)
                .conversationId(conversation.getId())
                .createdAt(now)
                .build());
        return conversation.getId();
    }

    @Override
    public void writeMessage(UUID conversationId, String role, String content) {
        messageRepository.save(AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .role(role)
                .content(content)
                .createdAt(Instant.now())
                .build());
        conversationRepository.findById(conversationId).ifPresent(conversation -> {
            conversation.setUpdatedAt(Instant.now());
            conversationRepository.save(conversation);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public List<GateChatMessageView> findMessagesByGateId(UUID gateId) {
        return linkRepository.findByGateId(gateId)
                .map(link -> messageRepository.findByConversationIdOrderByCreatedAtAsc(link.getConversationId()))
                .orElse(List.of())
                .stream()
                .map(message -> new GateChatMessageView(
                        message.getId(), message.getRole(), message.getContent(), message.getCreatedAt()))
                .toList();
    }

    @Override
    public void deleteByGateIds(Collection<UUID> gateIds) {
        if (gateIds == null || gateIds.isEmpty()) {
            return;
        }
        List<GateConversationLink> links = linkRepository.findByGateIdIn(gateIds);
        if (links.isEmpty()) {
            return;
        }
        for (GateConversationLink link : links) {
            conversationRepository.deleteById(link.getConversationId());
        }
        linkRepository.deleteAllInBatch(links);
    }
}
