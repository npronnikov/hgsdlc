package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.domain.assistant.ProposalKind;
import ru.hgd.sdlc.domain.assistant.ProposalStatus;
import java.time.Instant;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Current chat-only capabilities and compatibility of persisted historical proposals over HTTP.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class AssistantProposalControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AssistantProposalService proposalService;

    @Autowired
    private AssistantConversationRepository conversationRepository;

    @Autowired
    private AssistantProposalRepository proposalRepository;

    @Autowired
    private AssistantEventBus eventBus;

    @Test
    void decideAcceptReturnsUpdatedProposal() throws Exception {
        String token = loginAs("test", "test");
        UUID conversationId = createConversation(token);
        UUID proposalId = createProposal(conversationId, ownerOf(conversationId));

        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", proposalId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"accept\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(proposalId.toString()))
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.decided_at").isNotEmpty())
                .andExpect(jsonPath("$.data.payload.flowId").value("11111111-1111-1111-1111-111111111111"));
    }

    @Test
    void decideOnForeignProposalReturns404() throws Exception {
        String adminToken = loginAs("admin", "admin");
        UUID adminConversation = createConversation(adminToken);
        UUID adminProposal = createProposal(adminConversation, ownerOf(adminConversation));
        String testToken = loginAs("test", "test");

        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", adminProposal)
                        .header("Authorization", "Bearer " + testToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"decline\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void decideSecondTimeReturns409() throws Exception {
        String token = loginAs("test", "test");
        UUID conversationId = createConversation(token);
        UUID proposalId = createProposal(conversationId, ownerOf(conversationId));

        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", proposalId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"accept\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", proposalId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"decline\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void decideWithUnknownActionReturns400() throws Exception {
        String token = loginAs("test", "test");
        UUID conversationId = createConversation(token);
        UUID proposalId = createProposal(conversationId, ownerOf(conversationId));

        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", proposalId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"maybe\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listReturnsOwnerScopedProposals() throws Exception {
        String token = loginAs("test", "test");
        UUID conversationId = createConversation(token);
        createProposal(conversationId, ownerOf(conversationId));

        String adminToken = loginAs("admin", "admin");
        UUID adminConversation = createConversation(adminToken);

        mockMvc.perform(get("/api/assistant/proposals")
                        .param("conversationId", conversationId.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].type").value("flow_edit"))
                .andExpect(jsonPath("$.data[0].status").value("PENDING"));

        // A foreign conversation simply reads as empty (no cross-tenant leak).
        mockMvc.perform(get("/api/assistant/proposals")
                        .param("conversationId", adminConversation.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void listAfterConversationSoftDeleteReturnsEmpty() throws Exception {
        String token = loginAs("test", "test");
        UUID conversationId = createConversation(token);
        createProposal(conversationId, ownerOf(conversationId));

        conversationRepository.deleteById(conversationId);

        mockMvc.perform(get("/api/assistant/proposals")
                        .param("conversationId", conversationId.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void decideAfterConversationSoftDeleteReturns404() throws Exception {
        String token = loginAs("test", "test");
        UUID conversationId = createConversation(token);
        UUID proposalId = createProposal(conversationId, ownerOf(conversationId));

        conversationRepository.deleteById(conversationId);

        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", proposalId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"accept\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void unauthenticatedRequestsReturn401() throws Exception {
        mockMvc.perform(get("/api/assistant/proposals").param("conversationId", UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/assistant/proposals/pending"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"accept\"}"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * F16: the owner-wide PENDING list rehydrates the client store after a reload /
     * SSE reconnect gap — decided rows, soft-deleted conversations and foreign users'
     * proposals must not appear.
     */
    @Test
    void pendingListIsOwnerWidePendingOnly() throws Exception {
        String token = loginAs("test", "test");
        UUID convA = createConversation(token);
        UUID proposalA = createProposal(convA, ownerOf(convA));
        UUID convB = createConversation(token);
        UUID proposalB = createProposal(convB, ownerOf(convB));
        UUID convC = createConversation(token);
        UUID proposalC = createProposal(convC, ownerOf(convC));

        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", proposalB)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"accept\"}"))
                .andExpect(status().isOk());
        conversationRepository.deleteById(convC);

        String adminToken = loginAs("admin", "admin");
        UUID adminConv = createConversation(adminToken);
        UUID adminProposal = createProposal(adminConv, ownerOf(adminConv));

        String body = mockMvc.perform(get("/api/assistant/proposals/pending")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Set<String> ids = new HashSet<>();
        for (JsonNode p : objectMapper.readTree(body).path("data")) {
            ids.add(p.path("id").asText());
            assertEquals("PENDING", p.path("status").asText());
        }
        assertTrue(ids.contains(proposalA.toString()), "the user's own PENDING proposal must rehydrate");
        assertFalse(ids.contains(proposalB.toString()), "a decided proposal must be excluded");
        assertFalse(ids.contains(proposalC.toString()), "a soft-deleted conversation's proposal must be excluded");
        assertFalse(ids.contains(adminProposal.toString()), "another user's proposal must not leak");
    }

    @Test
    void currentChatOnlyCapabilitiesDoNotOpenProposalEventSubscriptions() throws Exception {
        String token = loginAs("test", "test");
        UUID conversationId = createConversation(token);
        UUID owner = ownerOf(conversationId);

        mockMvc.perform(get("/api/assistant/capabilities").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.proposals_enabled").value(false));
        mockMvc.perform(get("/api/assistant/events").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent()).andExpect(request().asyncNotStarted());
        assertFalse(eventBus.hasSubscribers(owner));

        UUID pendingId = createProposal(conversationId, owner);
        var change = new AssistantChangedEvent(AssistantChangedEvent.SCHEMA_VERSION, owner, pendingId,
                AssistantEventType.PROPOSAL);
        var rehydrated = proposalService.eventFor(change).orElseThrow();
        var pending = objectMapper.readTree(rehydrated.json());
        assertEquals("Add approval gate", pending.path("title").asText());
        assertEquals("PENDING", pending.path("status").asText());
        assertEquals(AssistantEventType.PROPOSAL, rehydrated.type());

        mockMvc.perform(post("/api/assistant/proposals/{id}/decide", pendingId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"accept\"}"))
                .andExpect(status().isOk());
        var decided = proposalService.eventFor(change).orElseThrow();
        assertEquals(AssistantEventType.PROPOSAL_DECIDED, decided.type());
        assertEquals("ACCEPTED", objectMapper.readTree(decided.json()).path("status").asText());
        assertFalse(eventBus.hasSubscribers(owner));
    }

    private String loginAs(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(java.util.Map.of(
                "username", username,
                "password", password));
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("token").asText();
    }

    private UUID createConversation(String token) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/assistant/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("context_key", "flow-editor:" + UUID.randomUUID()))))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText());
    }

    private UUID ownerOf(UUID conversationId) {
        return conversationRepository.findById(conversationId)
                .orElseThrow(() -> new IllegalStateException("conversation vanished: " + conversationId))
                .getOwnerUserId();
    }

    private UUID createProposal(UUID conversationId, UUID ownerUserId) {
        var proposal = AssistantProposalEntity.builder().id(UUID.randomUUID())
                .conversationId(conversationId).ownerUserId(ownerUserId).type(ProposalKind.FLOW_EDIT)
                .title("Add approval gate").description("Inserts a gate after build")
                .payloadJson("{\"flowId\":\"11111111-1111-1111-1111-111111111111\",\"yaml\":\"nodes:\\n  - id: n1\\n\"}")
                .status(ProposalStatus.PENDING).createdAt(Instant.now()).build();
        return proposalRepository.save(proposal).getId();
    }

}
