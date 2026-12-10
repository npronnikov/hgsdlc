package ru.hgd.sdlc.adapters.persistence.assistant;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.execution.GateConversationLink;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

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
    private final WorkerRegistryRepository registry;
    private final JdbcTemplate jdbc;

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

    @Override
    public UUID resolveOwnedConversation(Identity owner, RunEntity run, GateInstanceEntity gate, UUID ownerUserId,
            Runnable requireAccess) {
        if (!registry.lockCurrentIncarnation(owner) || registry.findByWorkerId(owner.workerId())
                .filter(entry -> entry.state() == State.READY || entry.state() == State.DRAINING).isEmpty()) {
            throw new RunWorkerUnavailableException("The assigned Gate worker is unavailable");
        }
        UUID runId = run.getId();
        if (jdbc.queryForList("""
                SELECT id FROM runs WHERE id=? AND worker_id=? FOR UPDATE
                """, UUID.class, runId, owner.workerId()).isEmpty()) {
            throw new RunWorkerUnavailableException("The worker no longer owns this Run");
        }
        if (jdbc.queryForList("""
                SELECT id FROM runs WHERE id=? AND resource_version=? AND cleared_at IS NULL
                    AND status NOT IN ('STOPPING', 'CANCELLED')
                """, UUID.class, runId, run.getResourceVersion()).isEmpty()
                || jdbc.queryForList("""
                SELECT id FROM gate_instances WHERE id=? AND run_id=? AND resource_version=? FOR UPDATE
                """, UUID.class, gate.getId(), runId, gate.getResourceVersion()).isEmpty()) {
            throw new ConflictException("The Run or Gate changed before the conversation was bound");
        }
        requireAccess.run();
        UUID conversationId = resolveOrCreateConversation(
                gate.getId(), ownerUserId, run.getFlowSnapshotJson(), gate.getNodeId());
        linkRepository.flush();
        if (jdbc.update("""
                UPDATE assistant_conversations SET worker_id=?, bound_run_id=?
                WHERE id=? AND deleted_at IS NULL AND conversation_kind='GATE'
                    AND ((worker_id IS NULL AND bound_run_id IS NULL) OR (worker_id=? AND bound_run_id=?))
                """, owner.workerId(), runId, conversationId, owner.workerId(), runId) != 1) {
            throw new ConflictException("The Gate conversation binding changed");
        }
        return conversationId;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> findBoundConversationId(UUID gateId, UUID runId, String workerId) {
        return jdbc.queryForList("""
                SELECT c.id FROM assistant_conversations c JOIN gate_conversation_link l ON l.conversation_id=c.id
                WHERE l.gate_id=? AND c.bound_run_id=? AND c.worker_id=?
                    AND c.conversation_kind='GATE' AND c.deleted_at IS NULL
                """, UUID.class, gateId, runId, workerId).stream().findFirst();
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
