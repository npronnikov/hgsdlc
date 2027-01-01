package ru.hgd.sdlc.adapters.persistence.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.GateChatBacklinkReader;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.GateConversationAccess;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateChatPage;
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

/** Owns Gate links and their owner/Run/Gate admission locks. */
@Repository
@Transactional
@RequiredArgsConstructor
public class GateChatStoreImpl implements GateChatStore, GateChatBacklinkReader {

    private static final Logger log = LoggerFactory.getLogger(GateChatStoreImpl.class);
    private static final String FALLBACK_CHAT_TITLE = "Gate chat";
    private static final int TITLE_MAX_LENGTH = 120;

    private final GateConversationLinkJpaRepository linkRepository;
    private final GateConversationAccess conversations;
    private final ObjectMapper objectMapper;
    private final WorkerRegistryRepository registry;
    private final JdbcTemplate jdbc;

    // Caller holds the owner/Run/Gate locks. It also repairs links to soft-deleted conversations.
    private UUID resolveOrCreateConversation(UUID gateId, UUID ownerUserId, String flowSnapshotJson, String nodeId) {
        var current = conversations.findCurrent(gateId, ownerUserId);
        if (current.isPresent()) return current.get();
        Instant now = Instant.now();
        UUID conversationId = conversations.create(ownerUserId, gateId, resolveChatTitle(flowSnapshotJson, nodeId), now);
        linkRepository.save(GateConversationLink.builder()
                .gateId(gateId)
                .conversationId(conversationId)
                .createdAt(now)
                .build());
        return conversationId;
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
        conversations.bind(conversationId, owner.workerId(), runId);
        return conversationId;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> findBoundConversationId(UUID gateId, UUID runId, String workerId, UUID userId) {
        return conversations.findBoundConversationId(gateId, runId, workerId, userId);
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
    public Optional<String> acceptQuestion(UUID id, UUID userId, String question, String key) {
        return conversations.acceptQuestion(id, userId, question, key);
    }

    @Override
    public void recordAnswer(UUID id, String answer, String key, boolean error) {
        conversations.recordAnswer(id, answer, key, error);
    }

    @Override
    public void deleteByRunIds(Collection<UUID> runs) {
        conversations.deleteByRunIds(runs);
    }

    @Override
    @Transactional(readOnly = true)
    public GateChatPage history(UUID gateId, UUID userId) {
        return conversations.findCurrent(gateId, userId)
                .map(id -> new GateChatPage(id, conversations.messages(id)))
                .orElseGet(() -> new GateChatPage(null, List.of()));
    }

    @Override
    public void reset(UUID gateId, UUID userId, UUID expectedId) {
        var current = conversations.findCurrent(gateId, userId)
                .filter(expectedId::equals)
                .orElseThrow(() -> new ConflictException("The Gate chat changed"));
        conversations.delete(List.of(current));
        linkRepository.deleteByConversationId(current);
        resolveOrCreateConversation(gateId, userId, null, null);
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
        conversations.delete(links.stream().map(GateConversationLink::getConversationId).toList());
        linkRepository.deleteAllInBatch(links);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, GateChatInfoView> findChatInfoByGateIds(Collection<UUID> gateIds, UUID userId) {
        return conversations.findChatInfoByGateIds(gateIds, userId);
    }
}
