package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantProposalController;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.auth.User;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FEAT-1 REST coverage: proposal list/decide over MockMvc (owner scoping, 404/409/400/401) and
 * the SSE stream pinned by materializing {@code body.writeTo(...)} — MockMvc does not wait for
 * the StreamingResponseBody async worker, so the endpoint is exercised via the autowired
 * controller (the project's streaming-mockmvc gotcha).
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AssistantProposalControllerTest {

    private static final String BLOCK = """
            {"type":"flow_edit","title":"Add approval gate","description":"Inserts a gate after build","payload":{"flowId":"11111111-1111-1111-1111-111111111111","yaml":"nodes:\\n  - id: n1\\n"}}""";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AssistantProposalService proposalService;

    @Autowired
    private AssistantProposalController proposalController;

    @Autowired
    private AssistantConversationRepository conversationRepository;

    @Autowired
    private UserRepository userRepository;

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
    void eventsStreamEmitsProposalFramesAndCleansUpAfterClose() throws Exception {
        String token = loginAs("test", "test");
        UUID conversationId = createConversation(token);
        UUID owner = ownerOf(conversationId);
        User principal = userRepository.findByUsername("test").orElseThrow();
        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(principal);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StreamingResponseBody body = proposalController.events(authentication).getBody();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<?> streamed;
        try {
            streamed = executor.submit(() -> {
                try {
                    body.writeTo(out);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            });

            waitForContains(out, ": connected");

            createProposal(conversationId, owner);
            waitForContains(out, "event: proposal\n");
            AssistantProposalEntity proposal = proposalService.list(owner, conversationId).get(0);
            String wire = out.toString(StandardCharsets.UTF_8);
            assertTrue(wire.contains("\"title\":\"Add approval gate\""));
            assertTrue(wire.contains("\"status\":\"PENDING\""));
            assertFalse(wire.contains("event: proposal_decided"), "nothing decided yet");

            mockMvc.perform(post("/api/assistant/proposals/{id}/decide", proposal.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"action\":\"accept\"}"))
                    .andExpect(status().isOk());
            waitForContains(out, "event: proposal_decided\n");
            assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"status\":\"ACCEPTED\""));
        } finally {
            executor.shutdownNow();
        }
        // Interrupt ends the parked body; the unsubscribe must have run with it.
        streamed.get(10, TimeUnit.SECONDS);
        int sizeAfterClose = out.size();
        eventBus.publish(owner, new AssistantEventBus.Event(AssistantEventType.PROPOSAL, "{}"));
        Thread.sleep(150);
        assertEquals(sizeAfterClose, out.size(), "events after the stream closed must not be delivered");
    }

    /**
     * F15: eventBus.publish must not block on a wedged (half-open, no FIN) subscriber.
     * The per-connection writer owns the socket; publish only offers to its queue, so a
     * write stuck holding the monitor pins that virtual thread — never the publisher.
     */
    @Test
    void publishDoesNotBlockWhenTheConnectionWriterIsWedged() throws Exception {
        User principal = userRepository.findByUsername("test").orElseThrow();
        UUID owner = principal.getId();
        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(principal);

        CountDownLatch writeStarted = new CountDownLatch(1);
        CountDownLatch releaseWrite = new CountDownLatch(1);
        OutputStream wedged = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                writeStarted.countDown();
                try {
                    releaseWrite.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("broken pipe");
            }
        };
        StreamingResponseBody body = proposalController.events(authentication).getBody();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> streamed = executor.submit(() -> {
                try {
                    body.writeTo(wedged);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            });
            assertTrue(writeStarted.await(5, TimeUnit.SECONDS),
                    "the writer must reach the (wedged) connected-comment write");

            long started = System.nanoTime();
            eventBus.publish(owner, new AssistantEventBus.Event(AssistantEventType.PROPOSAL, "{}"));
            long publishMillis = (System.nanoTime() - started) / 1_000_000L;
            assertTrue(publishMillis < 1_000,
                    "publish must stay non-blocking while the writer is stuck in write(), took " + publishMillis + "ms");

            releaseWrite.countDown();
            streamed.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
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
                        .header("Authorization", "Bearer " + token))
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
        String stripped = proposalService.extractAndCreate(
                conversationId, ownerUserId, "suggestion below\n\n```assistant-proposal\n" + BLOCK + "\n```");
        assertTrue(stripped.startsWith("suggestion below"), "extraction must strip the fenced block");
        return proposalService.list(ownerUserId, conversationId).get(0).getId();
    }

    private static void waitForContains(ByteArrayOutputStream out, String needle) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            if (out.toString(StandardCharsets.UTF_8).contains(needle)) {
                return;
            }
            Thread.sleep(25);
        }
        String wire = out.toString(StandardCharsets.UTF_8);
        assertTrue(wire.contains(needle), "expected SSE stream to contain <" + needle + ">, got: " + wire);
    }
}
