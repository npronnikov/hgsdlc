package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.AssistantContextRender;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary/contract tests for the pure render helpers extracted into
 * {@link AssistantContextRender} — the "testable pure function" payoff of the
 * god-class decomposition. Pins capHead boundary, tailOf line/byte order,
 * lenient parseUuid, JSON-safe extractPayloadString, and firstEntityId.
 */
class AssistantContextRenderTest {

    @Test
    void capHeadAddsMarkerOnlyWhenExceeding() {
        assertNull(AssistantContextRender.capHead(null, 10));
        assertEquals("abc", AssistantContextRender.capHead("abc", 10));
        // Exactly at the boundary → NOT truncated.
        assertEquals("abcdefghij", AssistantContextRender.capHead("abcdefghij", 10));
        // One over → truncated with marker.
        assertEquals("abcdefghij…[truncated]", AssistantContextRender.capHead("abcdefghijk", 10));
    }

    @Test
    void redactCappedReplacesSecretStraddlingTheCapBoundary() {
        // PEM whose END marker sits far beyond the cap: redaction must run BEFORE the
        // head-cap so the whole key is replaced, not truncated mid-body.
        String pem = "-----BEGIN OPENSSH PRIVATE KEY-----\n"
                + "b3BlbnNzaC1rZXktdjEAAAAAB3NzaC1yc2EAAAADAQABAAABgQ\n".repeat(100)
                + "-----END OPENSSH PRIVATE KEY-----";
        String dirty = "x".repeat(100) + pem;

        String out = AssistantContextRender.redactCapped(dirty, 200);
        assertTrue(out.contains("[REDACTED:private_key]"), out);
        assertFalse(out.contains("BEGIN OPENSSH"), out);
        assertFalse(out.contains("b3BlbnNzaC1rZXk"), out);

        // Cap still bounds the size — applied AFTER redaction, on the safe text.
        String capped = AssistantContextRender.redactCapped(dirty, 50);
        assertTrue(capped.endsWith("…[truncated]"), capped);
        assertFalse(capped.contains("BEGIN OPENSSH"), capped);
        assertFalse(capped.contains("b3BlbnNzaC1rZXk"), capped);

        // Blank/null keep the JSON-key-omission semantics of redact().
        assertNull(AssistantContextRender.redactCapped(null, 10));
        assertNull(AssistantContextRender.redactCapped("   ", 10));
    }

    @Test
    void tailOfTakesLinesFirstThenBytes() {
        assertEquals("", AssistantContextRender.tailOf(null, 5, 100));
        // Fewer lines than maxLines → all kept.
        assertEquals("a\nb\nc", AssistantContextRender.tailOf("a\nb\nc", 5, 100));
        // More lines than maxLines → last N lines.
        assertEquals("b\nc", AssistantContextRender.tailOf("a\nb\nc", 2, 100));
        // Byte cap applied after the line cap, from the tail.
        assertEquals("de", AssistantContextRender.tailOf("abcde", 5, 2));
    }

    @Test
    void tailOfByBytesOnly() {
        assertEquals("", AssistantContextRender.tailOf(null, 8));
        assertEquals("abc", AssistantContextRender.tailOf("abc", 8));
        assertEquals("cde", AssistantContextRender.tailOf("abcde", 3));
    }

    @Test
    void parseUuidIsLenient() {
        assertNull(AssistantContextRender.parseUuid(null));
        assertNull(AssistantContextRender.parseUuid("not-a-uuid"));
        // Trims surrounding whitespace, accepts a real UUID.
        UUID u = UUID.randomUUID();
        assertEquals(u, AssistantContextRender.parseUuid("  " + u + "  "));
    }

    @Test
    void extractPayloadStringReadsOnlyTextualNode() throws Exception {
        ObjectMapper om = new ObjectMapper();
        String payload = om.writeValueAsString(Map.of("user_instructions", "do the thing"));
        assertEquals("do the thing", AssistantContextRender.extractPayloadString(om, payload, "user_instructions"));

        // A non-textual node yields null (never a coerced string).
        String numeric = om.writeValueAsString(Map.of("user_instructions", 42));
        assertNull(AssistantContextRender.extractPayloadString(om, numeric, "user_instructions"));

        // Null / blank payload and malformed JSON all yield null without throwing.
        assertNull(AssistantContextRender.extractPayloadString(om, null, "user_instructions"));
        assertNull(AssistantContextRender.extractPayloadString(om, "   ", "user_instructions"));
        assertNull(AssistantContextRender.extractPayloadString(om, "{bad json", "user_instructions"));
    }

    @Test
    void firstEntityIdPicksFirstNonBlankOfCaseInsensitiveType() {
        ChatContext.EntityId blank = new ChatContext.EntityId("RUN", "   ");
        ChatContext.EntityId first = new ChatContext.EntityId("RUN", "  r1 ");
        ChatContext.EntityId second = new ChatContext.EntityId("run", "r2"); // case-insensitive type match
        ChatContext ctx = new ChatContext(null, null, List.of(blank, first, second));

        assertEquals("r1", AssistantContextRender.firstEntityId(ctx, "RUN"));
        assertNull(AssistantContextRender.firstEntityId(ctx, "FLOW"));
        assertNull(AssistantContextRender.firstEntityId(null, "RUN"));
    }
}
