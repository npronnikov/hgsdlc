package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.LocalAssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.assistant.ProposalKind;
import ru.hgd.sdlc.domain.assistant.ProposalStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FEAT-1 unit coverage: fenced-block extraction (strip/keep semantics, PENDING creation,
 * SSE fan-out) and the decide lifecycle (owner-only 404, non-PENDING 409).
 */
class AssistantProposalServiceTest {

    private static final String VALID_BLOCK = """
            {"type":"flow_edit","title":"Add approval gate","description":"Inserts a gate after build","payload":{"flowId":"11111111-1111-1111-1111-111111111111","yaml":"nodes:\\n  - id: n1\\n"}}""";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private AssistantProposalRepository proposalRepository;
    private AssistantConversationRepository conversationRepository;
    private AssistantEventBus eventBus;
    private AssistantProposalService service;

    private UUID owner;
    private UUID conversationId;
    private List<AssistantEventBus.Event> events;

    @BeforeEach
    void setUp() {
        proposalRepository = mock(AssistantProposalRepository.class);
        when(proposalRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        conversationRepository = mock(AssistantConversationRepository.class);
        when(conversationRepository.findById(any()))
                .thenAnswer(inv -> Optional.of(mock(AssistantConversationEntity.class)));
        eventBus = new AssistantEventBus();
        service = new AssistantProposalService(proposalRepository, conversationRepository, new LocalAssistantEventPublisher(eventBus), objectMapper);

        owner = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        events = new CopyOnWriteArrayList<>();
        eventBus.subscribe(owner, events::add);
    }

    @Test
    void splitEventRehydratesOnlyCurrentOwnerProposalAndHandlesLaterDecision() throws Exception {
        UUID proposalId = UUID.randomUUID();
        var proposal = AssistantProposalEntity.builder().id(proposalId).conversationId(conversationId)
                .ownerUserId(owner).type(ProposalKind.FLOW_EDIT).status(ProposalStatus.PENDING)
                .title("Edit").payloadJson("{\"flowId\":\"flow\",\"yaml\":\"nodes: []\"}").createdAt(Instant.now()).build();
        when(proposalRepository.findById(proposalId)).thenReturn(Optional.of(proposal));
        var signal = new AssistantChangedEvent(AssistantChangedEvent.SCHEMA_VERSION, owner, proposalId, AssistantEventType.PROPOSAL);
        var event = service.eventFor(signal).orElseThrow();
        assertEquals(AssistantEventType.PROPOSAL, event.type());
        assertEquals(proposalId.toString(), objectMapper.readTree(event.json()).path("id").asText());
        assertTrue(service.eventFor(new AssistantChangedEvent(AssistantChangedEvent.SCHEMA_VERSION,
                UUID.randomUUID(), proposalId, AssistantEventType.PROPOSAL)).isEmpty());
        proposal.setStatus(ProposalStatus.ACCEPTED);
        proposal.setDecidedAt(Instant.now());
        assertEquals(AssistantEventType.PROPOSAL_DECIDED, service.eventFor(signal).orElseThrow().type());
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.empty());
        assertTrue(service.eventFor(signal).isEmpty());
    }

    @Test
    void chatOnlyRendersSuggestedYamlWithoutPersistingAProposal() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "chatOnly", true);
        String reply = "Suggested flow:\n\n```assistant-proposal\n" + VALID_BLOCK + "\n```";
        String display = service.extractAndCreate(conversationId, owner, reply);
        assertEquals(display, service.stripValidBlocks(reply));
        assertTrue(display.contains("```yaml\nnodes:\n  - id: n1"));
        assertFalse(display.contains("assistant-proposal"));
        assertTrue(events.isEmpty());
        verify(proposalRepository, times(0)).save(any());
    }

    @Test
    void extractStripsValidBlockCreatesPendingAndPublishes() throws Exception {
        String reply = "Here is my suggestion.\n\n```assistant-proposal\n"
                + VALID_BLOCK + "\n```\n\nHope this helps.";

        String stripped = service.extractAndCreate(conversationId, owner, reply);

        assertFalse(stripped.contains("assistant-proposal"), "the block must be cut from the reply text");
        assertFalse(stripped.contains("11111111-1111"), "the payload must not stay in the reply text");
        assertTrue(stripped.contains("Here is my suggestion."), "surrounding text must survive");
        assertTrue(stripped.contains("Hope this helps."));
        assertFalse(stripped.contains("\n\n\n"), "left-behind blank-line gaps must collapse");

        ArgumentCaptor<AssistantProposalEntity> cap = ArgumentCaptor.forClass(AssistantProposalEntity.class);
        verify(proposalRepository, times(1)).save(cap.capture());
        AssistantProposalEntity saved = cap.getValue();
        assertEquals(conversationId, saved.getConversationId());
        assertEquals(owner, saved.getOwnerUserId());
        assertEquals(ProposalKind.FLOW_EDIT, saved.getType());
        assertEquals("Add approval gate", saved.getTitle());
        assertEquals(ProposalStatus.PENDING, saved.getStatus());
        assertNotNull(saved.getCreatedAt());
        JsonNode payload = objectMapper.readTree(saved.getPayloadJson());
        assertEquals("11111111-1111-1111-1111-111111111111", payload.path("flowId").asText());
        assertTrue(payload.path("yaml").asText().contains("nodes:"));

        assertEquals(1, events.size(), "exactly one SSE event per block");
        AssistantEventBus.Event event = events.get(0);
        assertEquals(AssistantEventType.PROPOSAL, event.type());
        JsonNode data = objectMapper.readTree(event.json());
        assertEquals(saved.getId().toString(), data.path("id").asText());
        assertEquals("flow_edit", data.path("type").asText());
        assertEquals("PENDING", data.path("status").asText());
        assertEquals("11111111-1111-1111-1111-111111111111", data.path("payload").path("flowId").asText());
    }

    @Test
    void extractHandlesMultipleBlocksInOrder() {
        String second = """
                {"type":"flow_edit","title":"Second","description":"d2","payload":{"flowId":"22222222-2222-2222-2222-222222222222","yaml":"a: 1"}}""";
        String reply = "intro\n\n```assistant-proposal\n" + VALID_BLOCK
                + "\n```\n\nmiddle\n\n```assistant-proposal\n" + second + "\n```\n\noutro";

        String stripped = service.extractAndCreate(conversationId, owner, reply);

        verify(proposalRepository, times(2)).save(any());
        assertEquals(2, events.size());
        assertTrue(stripped.contains("intro"));
        assertTrue(stripped.contains("middle"));
        assertTrue(stripped.contains("outro"));
        assertFalse(stripped.contains("assistant-proposal"));
    }

    @Test
    void extractAcceptsDeltaPayloadWithoutFullYaml() throws Exception {
        String deltaBlock = """
                {"type":"flow_edit","title":"Добавить ноду ревью","payload":{"flowId":"11111111-1111-1111-1111-111111111111","delta":{"startLine":12,"endLine":14,"content":"    on_success: { transition: review }","baseLineCount":87}}}""";
        String reply = "intro\n\n```assistant-proposal\n" + deltaBlock + "\n```\n\noutro";

        String stripped = service.extractAndCreate(conversationId, owner, reply);

        assertFalse(stripped.contains("assistant-proposal"));
        ArgumentCaptor<AssistantProposalEntity> cap = ArgumentCaptor.forClass(AssistantProposalEntity.class);
        verify(proposalRepository, times(1)).save(cap.capture());
        JsonNode payload = objectMapper.readTree(cap.getValue().getPayloadJson());
        assertEquals(12, payload.path("delta").path("startLine").asInt());
        assertEquals(14, payload.path("delta").path("endLine").asInt());
        assertEquals(87, payload.path("delta").path("baseLineCount").asInt());
        assertEquals("    on_success: { transition: review }", payload.path("delta").path("content").asText());
        assertEquals(1, events.size());
    }

    @Test
    void extractAcceptsZeroEndLineAsTopInsertion() throws Exception {
        String block = "```assistant-proposal\n"
                + "{\"type\":\"flow_edit\",\"title\":\"Шапка\",\"payload\":{\"flowId\":\"x\",\"delta\":{\"startLine\":1,\"endLine\":0,\"content\":\"# top\",\"baseLineCount\":7}}}\n```";

        String stripped = service.extractAndCreate(conversationId, owner, "a\n" + block + "\nb");

        assertFalse(stripped.contains("assistant-proposal"));
        ArgumentCaptor<AssistantProposalEntity> cap = ArgumentCaptor.forClass(AssistantProposalEntity.class);
        verify(proposalRepository, times(1)).save(cap.capture());
        JsonNode delta = objectMapper.readTree(cap.getValue().getPayloadJson()).path("delta");
        assertEquals(0, delta.path("endLine").asInt());
        assertEquals(1, events.size());
    }

    @Test
    void extractKeepsIncompleteDeltaInline() {
        String noBaseCount = "```assistant-proposal\n"
                + "{\"type\":\"flow_edit\",\"title\":\"Нет baseLineCount\",\"payload\":{\"flowId\":\"x\",\"delta\":{\"startLine\":3,\"content\":\"a: 1\"}}}\n```";
        String noContent = "```assistant-proposal\n"
                + "{\"type\":\"flow_edit\",\"title\":\"Нет content\",\"payload\":{\"flowId\":\"x\",\"delta\":{\"startLine\":3,\"baseLineCount\":10}}}\n```";
        String beyondBase = "```assistant-proposal\n"
                + "{\"type\":\"flow_edit\",\"title\":\"Диапазон вне базы\",\"payload\":{\"flowId\":\"x\",\"delta\":{\"startLine\":500,\"content\":\"a: 1\",\"baseLineCount\":87}}}\n```";
        String endBeforeStart = "```assistant-proposal\n"
                + "{\"type\":\"flow_edit\",\"title\":\"endLine раньше startLine\",\"payload\":{\"flowId\":\"x\",\"delta\":{\"startLine\":12,\"endLine\":3,\"content\":\"a: 1\",\"baseLineCount\":87}}}\n```";
        String fractionalEnd = "```assistant-proposal\n"
                + "{\"type\":\"flow_edit\",\"title\":\"Дробный endLine\",\"payload\":{\"flowId\":\"x\",\"delta\":{\"startLine\":1,\"endLine\":1.5,\"content\":\"a: 1\",\"baseLineCount\":7}}}\n```";

        String stripped = service.extractAndCreate(conversationId, owner,
                "before\n" + noBaseCount + "\n" + noContent + "\n" + beyondBase + "\n" + endBeforeStart + "\n" + fractionalEnd + "\nafter");

        verify(proposalRepository, times(0)).save(any());
        assertTrue(events.isEmpty());
        assertTrue(stripped.contains(noBaseCount), "delta without baseLineCount is malformed and stays inline");
        assertTrue(stripped.contains(noContent), "delta without content is malformed and stays inline");
        assertTrue(stripped.contains(beyondBase), "a range beyond baseLineCount can never apply and stays inline");
        assertTrue(stripped.contains(endBeforeStart), "endLine before startLine-1 can never apply and stays inline");
        assertTrue(stripped.contains(fractionalEnd), "non-integer endLine is malformed and stays inline");
    }

    @Test
    void extractKeepsMalformedBlocksInlineAndCreatesNothing() {
        String brokenJson = "```assistant-proposal\n{not json at all\n```";
        String missingYaml = "```assistant-proposal\n"
                + "{\"type\":\"flow_edit\",\"title\":\"No yaml\",\"payload\":{\"flowId\":\"x\"}}\n```";

        String stripped = service.extractAndCreate(conversationId, owner,
                "before\n" + brokenJson + "\n" + missingYaml + "\nafter");

        verify(proposalRepository, times(0)).save(any());
        assertTrue(events.isEmpty(), "no SSE events for malformed blocks");
        assertTrue(stripped.contains(brokenJson), "malformed JSON must stay visible, not swallowed");
        assertTrue(stripped.contains(missingYaml), "flow_edit without yaml is malformed and stays inline");
        assertTrue(stripped.contains("before"));
        assertTrue(stripped.contains("after"));
    }

    @Test
    void extractNullAndEmptyPassThrough() {
        assertEquals("", service.extractAndCreate(conversationId, owner, null));
        assertEquals("", service.extractAndCreate(conversationId, owner, ""));
        assertEquals("plain", service.extractAndCreate(conversationId, owner, "plain"));
    }

    // F14: a reply without valid blocks must stay byte-identical — no blank-line
    // collapse, no trim (double blank lines inside a fence are meaningful YAML).
    @Test
    void extractLeavesBlocklessReplyByteIdentical() {
        String reply = "Intro:\n\n```yaml\na: 1\n\n\nb: 2\n```\n  indented trailing\n\n";

        assertEquals(reply, service.extractAndCreate(conversationId, owner, reply));
        verify(proposalRepository, times(0)).save(any());
        assertTrue(events.isEmpty());
    }

    @Test
    void extractKeepsLeadingAndTrailingWhitespaceWhenABlockWasRemoved() {
        String reply = "\n\n```assistant-proposal\n" + VALID_BLOCK + "\n```\n\ntail";

        String stripped = service.extractAndCreate(conversationId, owner, reply);

        assertEquals("\n\ntail", stripped);
    }

    // F12: the display path strips valid blocks too (live stream flush) without creating rows.
    @Test
    void stripValidBlocksRemovesValidBlocksAndCreatesNothing() {
        String reply = "before\n\n```assistant-proposal\n" + VALID_BLOCK + "\n```\n\nafter";

        String stripped = service.stripValidBlocks(reply);

        verify(proposalRepository, times(0)).save(any());
        assertTrue(events.isEmpty(), "display-path strip must not publish SSE events");
        assertEquals("before\n\nafter", stripped);
    }

    @Test
    void stripValidBlocksKeepsMalformedBlocksInline() {
        String broken = "```assistant-proposal\n{not json at all\n```";

        assertEquals("x\n" + broken + "\ny", service.stripValidBlocks("x\n" + broken + "\ny"));
    }

    @Test
    void decideAcceptMarksAcceptedAndPublishes() throws Exception {
        AssistantProposalEntity proposal = pending();
        when(proposalRepository.findById(proposal.getId())).thenReturn(Optional.of(proposal));

        AssistantProposalEntity decided = service.decide(proposal.getId(), owner, true);

        assertEquals(ProposalStatus.ACCEPTED, decided.getStatus());
        assertNotNull(decided.getDecidedAt());
        assertEquals(1, events.size());
        assertEquals(AssistantEventType.PROPOSAL_DECIDED, events.get(0).type());
        JsonNode data = objectMapper.readTree(events.get(0).json());
        assertEquals(proposal.getId().toString(), data.path("id").asText());
        assertEquals("ACCEPTED", data.path("status").asText());
    }

    @Test
    void decideDeclineMarksDeclined() {
        AssistantProposalEntity proposal = pending();
        when(proposalRepository.findById(proposal.getId())).thenReturn(Optional.of(proposal));

        assertEquals(ProposalStatus.DECLINED, service.decide(proposal.getId(), owner, false).getStatus());
    }

    @Test
    void decideForeignOrMissingProposalReadsAs404() {
        AssistantProposalEntity proposal = pending();
        when(proposalRepository.findById(proposal.getId())).thenReturn(Optional.of(proposal));

        assertThrows(NotFoundException.class, () -> service.decide(proposal.getId(), UUID.randomUUID(), true));
        when(proposalRepository.findById(any())).thenReturn(Optional.empty());
        assertThrows(NotFoundException.class, () -> service.decide(UUID.randomUUID(), owner, true));
        assertTrue(events.isEmpty());
    }

    @Test
    void decideOnSoftDeletedConversationReadsAs404() {
        AssistantProposalEntity proposal = pending();
        when(proposalRepository.findById(proposal.getId())).thenReturn(Optional.of(proposal));
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.decide(proposal.getId(), owner, true));
        assertTrue(events.isEmpty());
    }

    @Test
    void decideAlreadyDecidedProposalReturns409() {
        AssistantProposalEntity proposal = pending();
        proposal.setStatus(ProposalStatus.ACCEPTED);
        when(proposalRepository.findById(proposal.getId())).thenReturn(Optional.of(proposal));

        assertThrows(ConflictException.class, () -> service.decide(proposal.getId(), owner, true));
    }

    private AssistantProposalEntity pending() {
        return AssistantProposalEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .ownerUserId(owner)
                .type(ProposalKind.FLOW_EDIT)
                .title("Add approval gate")
                .description("Inserts a gate after build")
                .payloadJson("{\"flowId\":\"x\",\"yaml\":\"a: 1\"}")
                .status(ProposalStatus.PENDING)
                .createdAt(java.time.Instant.now())
                .build();
    }
}
