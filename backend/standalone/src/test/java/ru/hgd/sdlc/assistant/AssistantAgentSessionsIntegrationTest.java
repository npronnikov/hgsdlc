package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.assistant.model.AssistantTurnDetails;
import ru.hgd.sdlc.application.assistant.port.in.AssistantChats;
import ru.hgd.sdlc.application.assistant.port.in.AssistantContexts;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAgentSessions;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class AssistantAgentSessionsIntegrationTest extends AssistantChatIntegrationTestBase {
    @Autowired private AssistantAgentSessions sessions;
    @Autowired private AssistantContexts contexts;
    @Autowired private AssistantChats chats;
    private UUID chat;
    private User actor;

    @BeforeEach
    void init() {
        setUpAssistantTables("checkpoint-");
        actor = User.builder().id(ownerUserId).enabled(true).build();
        chat = chats.createConversation(ownerUserId, "screen:OVERVIEW").getId();
        sessions.start(chat, "codex", "session-a");
    }

    @Test
    void twoTurnsRestoreNativeStateAndKeepExactIndependentMaskedSnapshots() {
        byte[] bytes = "agent native test state".getBytes(StandardCharsets.UTF_8);
        String secret = "sk-ant-" + "x".repeat(34);
        sessions.beforePrompt(chat, "session-a", "m1", "first " + secret, 0);
        assertThrows(ConflictException.class, () -> chats.deleteConversation(chat, ownerUserId));
        sessions.checkpoint(chat, "session-a", bytes);
        var details = new AssistantTurnDetails(List.of("logs/app.log"), List.of("read:completed"), 321L, 54L);
        sessions.finishPrompt(chat, "session-a", "answer " + secret, true, details);
        String opaque = jdbcTemplate.queryForObject("SELECT state FROM assistant_agent_sessions WHERE conversation_id=?",
                String.class, chat);
        assertNotNull(opaque);
        assertNotEquals(Base64.getEncoder().encodeToString(bytes), opaque);
        var restored = sessions.find(chat).orElseThrow();
        assertArrayEquals(bytes, restored.state());
        assertEquals("m1", restored.model());
        assertEquals("m1", sessions.selectedModel(chat).orElseThrow());
        assertEquals(1, restored.revision());
        assertThrows(ConflictException.class, () -> sessions.beforePrompt(chat, "session-a", null, "stale", 0));
        assertThrows(ConflictException.class, () -> sessions.start(chat, "codex", "session-b"));

        String next = "second " + "д".repeat(40000);
        sessions.beforePrompt(chat, "session-a", "m2", next, 1);
        sessions.checkpoint(chat, "session-a", new byte[]{9});
        sessions.finishPrompt(chat, "session-a", "done", true);
        var turns = contexts.history(chat, actor).items();
        assertEquals(2, turns.size());
        assertEquals(details, turns.getFirst().details());
        assertEquals("m1", turns.getFirst().model());
        assertEquals("m2", turns.getLast().model());
        assertNull(turns.getLast().details());
        assertFalse(turns.get(0).prompt().contains(secret));
        assertFalse(turns.get(0).answer().contains(secret));
        assertEquals(next, turns.get(1).prompt());
        assertEquals("done", turns.get(1).answer());
        assertEquals("DONE", turns.get(1).status());
        assertArrayEquals(new byte[]{9}, sessions.find(chat).orElseThrow().state());
        assertThrows(NotFoundException.class, () -> contexts.history(chat, User.builder().id(UUID.randomUUID()).build()));
        chats.deleteConversation(chat, ownerUserId);
        assertThrows(NotFoundException.class, () -> contexts.history(chat, actor));
        assertThrows(NotFoundException.class, () -> sessions.find(chat));
        var fresh = chats.createConversation(ownerUserId, "screen:OVERVIEW").getId();
        assertNotEquals(chat, fresh);
        assertTrue(sessions.selectedModel(fresh).isEmpty());
        assertTrue(sessions.find(fresh).isEmpty());
        assertTrue(contexts.history(fresh, actor).items().isEmpty());
    }

    @Test
    void corruptedCheckpointFailsWithoutDiscardingTheReadableHistory() {
        sessions.beforePrompt(chat, "session-a", "m1", "question", 0);
        sessions.checkpoint(chat, "session-a", new byte[]{1, 2, 3});
        sessions.finishPrompt(chat, "session-a", "answer", true);
        jdbcTemplate.update("UPDATE assistant_agent_sessions SET revision=2 WHERE conversation_id=?", chat);
        assertThrows(AcpRuntimeException.class, () -> sessions.find(chat));
        jdbcTemplate.update("UPDATE assistant_agent_sessions SET state='broken!' WHERE conversation_id=?", chat);
        assertThrows(AcpRuntimeException.class, () -> sessions.find(chat));
        assertEquals("answer", contexts.history(chat, actor).items().getFirst().answer());
    }

    @Test
    void failedOrUnconfirmedTurnCannotSilentlyResumeOldState() {
        sessions.beforePrompt(chat, "session-a", null, "asked once", 0);
        assertThrows(AcpRuntimeException.class, () -> sessions.find(chat));
        sessions.finishPrompt(chat, "session-a", "partial", false);
        assertThrows(AcpRuntimeException.class, () -> sessions.find(chat));
        assertEquals("FAILED", contexts.history(chat, actor).items().getFirst().status());
    }

    @Test
    void changedRolesBlockBothRestorationAndContext() {
        jdbcTemplate.update("UPDATE assistant_agent_sessions SET access_scope='stale' WHERE conversation_id=?", chat);
        assertThrows(AcpRuntimeException.class, () -> sessions.find(chat));
        assertThrows(AcpRuntimeException.class, () -> contexts.history(chat, actor));
    }
}
