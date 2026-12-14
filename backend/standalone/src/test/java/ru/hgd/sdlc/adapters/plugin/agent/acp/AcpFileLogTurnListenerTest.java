package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AcpFileLogTurnListenerTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void onUsageWritesNormalizedTokenUsageRecord() throws Exception {
        Path log = tempDir.resolve("stdout.ndjson");
        try (AcpFileLogTurnListener listener = new AcpFileLogTurnListener(AcpTurnPolicy.AI_NODE, log, objectMapper)) {
            listener.onUsage(
                    new TokenUsage(120, 45, 8, 2, 6, 9, 165, true, 1, 0, Map.of()),
                    "acp:session/update.token_usage"
            );
        }

        JsonNode root = objectMapper.readTree(Files.readString(log).trim());
        assertEquals("token_usage", root.path("type").asText());
        assertEquals("acp:session/update.token_usage", root.path("data").path("source").asText());
        assertEquals(120, root.path("data").path("usage").path("input_tokens").asLong());
        assertEquals(45, root.path("data").path("usage").path("output_tokens").asLong());
        assertEquals(165, root.path("data").path("usage").path("total_tokens").asLong());
        assertTrue(root.path("data").path("usage").path("known").asBoolean());
    }
}
