package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.model.AssistantWireEvent;
import ru.hgd.sdlc.application.assistant.port.in.AssistantProposalEvents;
import ru.hgd.sdlc.application.assistant.port.in.AssistantProposals;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalText;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.assistant.ProposalKind;
import ru.hgd.sdlc.domain.assistant.ProposalStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// FEAT-1: the agent embeds proposals as ```assistant-proposal fenced JSON blocks in its reply;
// this service lifts them into PENDING rows + SSE events and owns the accept/decline lifecycle.
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantProposalService implements AssistantProposalText, AssistantProposalEvents, AssistantProposals {

    // Closing fence must sit at a line start; the JSON body is non-greedy up to it.
    private static final Pattern PROPOSAL_BLOCK = Pattern.compile(
            Pattern.quote(AssistantProposalText.PROPOSAL_FENCE_OPEN) + "[ \\t]*\\r?\\n(.*?)\\r?\\n```", Pattern.DOTALL);

    private static final int TITLE_MAX_LENGTH = 200;

    private final AssistantProposalRepository proposalRepository;
    private final AssistantConversationRepository conversationRepository;
    private final AssistantEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    @Value(WorkerExecutionMode.V2_EXPRESSION)
    private boolean chatOnly;

    /**
     * Strips valid proposal blocks from the reply text, persists each as PENDING and fans out an
     * SSE event. Malformed blocks stay inline (never silently swallow reply content). Joins the
     * caller's transaction so the reply and its proposals commit atomically.
     */
    public String extractAndCreate(UUID conversationId, UUID ownerUserId, String reply) {
        return strip(conversationId, ownerUserId, reply, !chatOnly);
    }

    /** Strips VALID proposal blocks from a display text without persisting anything (stream flush, F12). */
    @Override
    public String stripValidBlocks(String text) {
        return strip(null, null, text, false);
    }

    private String strip(UUID conversationId, UUID ownerUserId, String reply, boolean persist) {
        if (reply == null || reply.isEmpty()) {
            return reply == null ? "" : reply;
        }
        Matcher matcher = PROPOSAL_BLOCK.matcher(reply);
        StringBuilder kept = new StringBuilder();
        boolean removed = false;
        while (matcher.find()) {
            Parsed block = parse(matcher.group(1));
            if (block == null) {
                matcher.appendReplacement(kept, Matcher.quoteReplacement(matcher.group()));
                continue;
            }
            if (chatOnly) {
                String markdown = block.yaml() == null
                        ? "\n```json\n" + block.payloadJson() + "\n```\n"
                        : "\n```yaml\n" + block.yaml() + "\n```\n";
                matcher.appendReplacement(kept, Matcher.quoteReplacement(markdown));
                continue;
            }
            if (persist) {
                createProposal(conversationId, ownerUserId, block);
            }
            matcher.appendReplacement(kept, "");
            removed = true;
        }
        matcher.appendTail(kept);
        // Collapse ONLY the blank-line gaps left by removed blocks; a reply without valid
        // blocks stays byte-identical (F14: no global collapse, no trim).
        return removed ? kept.toString().replaceAll("\n{3,}", "\n\n") : kept.toString();
    }

    @Transactional(readOnly = true)
    public List<AssistantProposalEntity> list(UUID ownerUserId, UUID conversationId) {
        // LC-1: a soft-deleted conversation reads as absent, so its proposals are not listed either.
        if (conversationRepository.findById(conversationId).isEmpty()) {
            return List.of();
        }
        return proposalRepository.findByOwnerUserIdAndConversationId(ownerUserId, conversationId);
    }

    // Owner-wide PENDING list: client-side rehydration after a page reload or an SSE reconnect
    // gap (the bus has no replay buffer, so a frame published while disconnected is lost).
    @Transactional(readOnly = true)
    public List<AssistantProposalEntity> listPending(UUID ownerUserId) {
        return proposalRepository.findPendingByOwnerUserId(ownerUserId);
    }

    // Missing OR foreign reads as 404 (no cross-tenant leak); a second decision is a 409.
    @Transactional
    public AssistantProposalEntity decide(UUID proposalId, UUID callerUserId, boolean accept) {
        AssistantProposalEntity proposal = proposalRepository.findById(proposalId)
                .filter(p -> callerUserId.equals(p.getOwnerUserId()))
                .orElseThrow(() -> new NotFoundException("Proposal not found: " + proposalId));
        // LC-1: a proposal of a soft-deleted conversation is unreachable — read as absent, no SSE.
        if (conversationRepository.findById(proposal.getConversationId()).isEmpty()) {
            throw new NotFoundException("Conversation not found: " + proposal.getConversationId());
        }
        if (proposal.getStatus() != ProposalStatus.PENDING) {
            throw new ConflictException("Proposal already decided: " + proposalId);
        }
        proposal.setStatus(accept ? ProposalStatus.ACCEPTED : ProposalStatus.DECLINED);
        proposal.setDecidedAt(Instant.now());
        AssistantProposalEntity saved = proposalRepository.save(proposal);
        eventPublisher.publish(new AssistantChangedEvent(AssistantChangedEvent.SCHEMA_VERSION, callerUserId,
                saved.getId(), AssistantEventType.PROPOSAL_DECIDED), decidedEventJson(saved));
        return saved;
    }

    private void createProposal(UUID conversationId, UUID ownerUserId, Parsed block) {
        AssistantProposalEntity saved = proposalRepository.save(AssistantProposalEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .ownerUserId(ownerUserId)
                .type(block.type())
                .title(block.title())
                .description(block.description())
                .payloadJson(block.payloadJson())
                .status(ProposalStatus.PENDING)
                .createdAt(Instant.now())
                .build());
        eventPublisher.publish(new AssistantChangedEvent(AssistantChangedEvent.SCHEMA_VERSION, ownerUserId,
                saved.getId(), AssistantEventType.PROPOSAL), proposalEventJson(saved));
    }

    /** Rehydrates a split-transport signal from committed records, with the original owner scope. */
    @Transactional(readOnly = true)
    public Optional<AssistantWireEvent> eventFor(AssistantChangedEvent change) {
        return proposalRepository.findById(change.proposalId())
                .filter(p -> change.ownerUserId().equals(p.getOwnerUserId()))
                .filter(p -> conversationRepository.findById(p.getConversationId()).isPresent())
                .map(p -> {
                    if (p.getStatus() != ProposalStatus.PENDING) {
                        return new AssistantWireEvent(AssistantEventType.PROPOSAL_DECIDED, decidedEventJson(p));
                    }
                    return new AssistantWireEvent(AssistantEventType.PROPOSAL, proposalEventJson(p));
                });
    }

    private Parsed parse(String json) {
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            return null;
        }
        if (root == null || !root.isObject()) {
            return null;
        }
        // Unknown kinds read as malformed: the block stays inline instead of being
        // persisted as an unsupported proposal.
        ProposalKind type = ProposalKind.fromWireName(textOrNull(root.get("type")));
        String title = textOrNull(root.get("title"));
        String description = textOrNull(root.get("description"));
        JsonNode payload = root.get("payload");
        if (type == null || title == null || payload == null || !payload.isObject()) {
            return null;
        }
        // flow_edit must carry an applicable payload — the full yaml or, for large
        // flows, a line-delta; a half-filled delta reads as malformed (stays inline).
        if (type == ProposalKind.FLOW_EDIT
                && (textOrNull(payload.get("flowId")) == null
                || (textOrNull(payload.get("yaml")) == null && !isValidDelta(payload.get("delta"))))) {
            return null;
        }
        return new Parsed(
                type,
                TextUtil.truncate(title, TITLE_MAX_LENGTH),
                description,
                payload.toString(),
                textOrNull(payload.get("yaml")));
    }

    private String proposalEventJson(AssistantProposalEntity proposal) {
        ObjectNode event = objectMapper.createObjectNode();
        event.put("id", proposal.getId().toString());
        event.put("conversation_id", proposal.getConversationId().toString());
        event.put("type", proposal.getType().wireName());
        event.put("title", proposal.getTitle());
        if (proposal.getDescription() != null) {
            event.put("description", proposal.getDescription());
        }
        event.set("payload", payloadNode(proposal));
        event.put("status", proposal.getStatus().name());
        event.put("created_at", proposal.getCreatedAt().toString());
        return SecretRedactor.redactJson(event.toString());
    }

    private String decidedEventJson(AssistantProposalEntity proposal) {
        ObjectNode event = objectMapper.createObjectNode();
        event.put("id", proposal.getId().toString());
        event.put("conversation_id", proposal.getConversationId().toString());
        event.put("status", proposal.getStatus().name());
        event.put("decided_at", proposal.getDecidedAt().toString());
        return SecretRedactor.redactJson(event.toString());
    }

    private JsonNode payloadNode(AssistantProposalEntity proposal) {
        try {
            return objectMapper.readTree(proposal.getPayloadJson());
        } catch (JsonProcessingException ex) {
            return objectMapper.createObjectNode();
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String value = TextUtil.trimToNull(node.asText());
        return value == null ? null : value;
    }

    // Delta contract (skill proposals.md): 1-based startLine, optional inclusive endLine,
    // textual content (empty = delete the range) and the baseLineCount the coordinates
    // were computed against — the editor refuses the apply when the draft no longer matches.
    // Coordinates must live INSIDE the baseLineCount-pinned text: a delta that can never
    // apply (range beyond the base) reads as malformed, not as a dead PENDING card.
    private static boolean isValidDelta(JsonNode delta) {
        if (delta == null || !delta.isObject()) {
            return false;
        }
        int startLine = positiveIntOrZero(delta.get("startLine"));
        int baseLineCount = positiveIntOrZero(delta.get("baseLineCount"));
        if (startLine < 1 || baseLineCount < 1) {
            return false;
        }
        JsonNode content = delta.get("content");
        if (content == null || !content.isTextual()) {
            return false;
        }
        JsonNode endLine = delta.get("endLine");
        if (endLine == null || endLine.isNull()) {
            return startLine <= baseLineCount + 1;
        }
        // 0 (startLine-1 at the top) is the insertion encoding the client accepts too.
        if (!endLine.isIntegralNumber() || endLine.asInt() < 0) {
            return false;
        }
        int end = endLine.asInt();
        return end >= startLine - 1 && end <= baseLineCount && startLine <= baseLineCount + 1;
    }

    private static int positiveIntOrZero(JsonNode node) {
        return node != null && node.isIntegralNumber() && node.asInt() >= 1 ? node.asInt() : 0;
    }

    private record Parsed(ProposalKind type, String title, String description, String payloadJson, String yaml) {}
}
