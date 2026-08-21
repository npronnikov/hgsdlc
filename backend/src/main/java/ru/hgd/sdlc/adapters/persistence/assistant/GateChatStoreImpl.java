package ru.hgd.sdlc.adapters.persistence.assistant;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.execution.GateConversationLink;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

// Bridges the execution GateChatStore contract onto assistant conversation/message tables.
@Repository
@Transactional
@RequiredArgsConstructor
public class GateChatStoreImpl implements GateChatStore {

    private static final Logger log = LoggerFactory.getLogger(GateChatStoreImpl.class);
    private static final String FALLBACK_CHAT_TITLE = "Gate chat";
    private static final int TITLE_MAX_LENGTH = 120;

    private final GateConversationLinkJpaRepository linkRepository;
    private final AssistantConversationRepository conversationRepository;
    private final AssistantChatMessageRepository messageRepository;
    private final ObjectMapper objectMapper;

    @Override
    public UUID resolveOrCreateConversation(UUID gateId, UUID ownerUserId, String flowSnapshotJson, String nodeId) {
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
                        .title(resolveChatTitle(flowSnapshotJson, nodeId))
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

    private String resolveChatTitle(String flowSnapshotJson, String nodeId) {
        try {
            if (flowSnapshotJson != null && !flowSnapshotJson.isBlank()) {
                FlowModel flowModel = objectMapper.readValue(flowSnapshotJson, FlowModel.class);
                if (flowModel.getNodes() != null) {
                    String title = flowModel.getNodes().stream()
                            .filter(n -> nodeId != null && nodeId.equals(n.getId()))
                            .findFirst()
                            .map(NodeModel::getTitle)
                            .filter(t -> t != null && !t.isBlank())
                            .map(String::trim)
                            .orElse(null);
                    if (title != null) {
                        return truncate(title);
                    }
                }
            }
        } catch (JsonProcessingException ex) {
            log.warn("Failed to parse flow snapshot for gate chat title, node {}", nodeId);
        }
        if (nodeId != null && !nodeId.isBlank()) {
            return truncate(nodeId.trim());
        }
        return FALLBACK_CHAT_TITLE;
    }

    private String truncate(String title) {
        if (title.length() <= TITLE_MAX_LENGTH) {
            return title;
        }
        int end = TITLE_MAX_LENGTH;
        if (Character.isHighSurrogate(title.charAt(end - 1))) {
            end--;
        }
        return title.substring(0, end);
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

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, GateChatInfoView> findChatInfoByGateIds(Collection<UUID> gateIds) {
        if (gateIds == null || gateIds.isEmpty()) {
            return Map.of();
        }
        return linkRepository.findActiveChatInfoByGateIds(gateIds).stream()
                .collect(Collectors.toMap(
                        GateConversationLinkJpaRepository.GateChatInfoRow::getGateId,
                        row -> new GateChatInfoView(row.getConversationId(), row.getTitle())));
    }
}
