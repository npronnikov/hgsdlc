package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseRequest;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParser;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.EventFormat;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

class TokenUsageCaptureServiceTest {
    @TempDir
    Path tempDir;

    @Test
    void captureAfterAiInvocationPrefersAcpNormalizedTokenUsage() throws Exception {
        Path stdout = tempDir.resolve("stdout.ndjson");
        Path stderr = tempDir.resolve("stderr.ndjson");
        Files.writeString(stdout, """
                {"type":"agent_message_chunk","data":"hello"}
                {"type":"token_usage","data":{"source":"acp:session/update.token_usage","usage":{"input_tokens":120,"output_tokens":45,"cached_input_tokens":8,"cache_creation_input_tokens":2,"cache_read_input_tokens":6,"reasoning_output_tokens":9,"total_tokens":165}}}
                """, StandardCharsets.UTF_8);
        Files.writeString(stderr, "", StandardCharsets.UTF_8);

        TokenUsageTxService txService = mock(TokenUsageTxService.class);
        AgentTokenUsageParser fallback = new AgentTokenUsageParser() {
            @Override
            public EventFormat format() {
                return EventFormat.PLAIN;
            }

            @Override
            public AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request) {
                return new AgentTokenUsageParseResult(TokenUsage.unknown(), "fallback", List.of("fallback_called"));
            }
        };
        TokenUsageCaptureService service = new TokenUsageCaptureService(
                List.of(fallback),
                txService,
                new ObjectMapper(),
                AgentTemplateLoaderTestSupport.fromApplicationConfig()
        );

        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("ai_1")
                .agentSessionId("session-1")
                .build();

        service.captureAfterAiInvocation(run, execution, "qwen", stdout, stderr, 0);

        ArgumentCaptor<AgentTokenUsageParseResult> resultCaptor = ArgumentCaptor.forClass(AgentTokenUsageParseResult.class);
        verify(txService).persistCapturedUsage(
                eq(run.getId()),
                eq(execution.getId()),
                eq("qwen"),
                resultCaptor.capture()
        );

        AgentTokenUsageParseResult result = resultCaptor.getValue();
        assertTrue(result.usage().known());
        assertEquals(120, result.usage().inputTokens());
        assertEquals(45, result.usage().outputTokens());
        assertEquals(165, result.usage().totalTokens());
        assertEquals("stdout:acp.token_usage", result.source());
    }

    @Test
    void captureAfterAiInvocationFallsBackToAgentSpecificParserWhenAcpUsageMissing() throws Exception {
        Path stdout = tempDir.resolve("legacy-stdout.ndjson");
        Path stderr = tempDir.resolve("legacy-stderr.ndjson");
        Files.writeString(stdout, """
                {"type":"turn.completed","usage":{"input_tokens":12,"output_tokens":7,"total_tokens":19}}
                """, StandardCharsets.UTF_8);
        Files.writeString(stderr, "", StandardCharsets.UTF_8);

        TokenUsageTxService txService = mock(TokenUsageTxService.class);
        AgentTokenUsageParser codexParser = new AgentTokenUsageParser() {
            @Override
            public EventFormat format() {
                return EventFormat.ITEM_JSON;
            }

            @Override
            public AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request) {
                return new AgentTokenUsageParseResult(
                        new TokenUsage(12, 7, 0, 0, 0, 0, 19, true, 1, 0, Map.of()),
                        "stdout:legacy.agent",
                        List.of()
                );
            }
        };
        TokenUsageCaptureService service = new TokenUsageCaptureService(
                List.of(codexParser),
                txService,
                new ObjectMapper(),
                AgentTemplateLoaderTestSupport.fromApplicationConfig()
        );

        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("ai_1")
                .agentSessionId("session-1")
                .build();

        service.captureAfterAiInvocation(run, execution, "codex", stdout, stderr, 0);

        ArgumentCaptor<AgentTokenUsageParseResult> resultCaptor = ArgumentCaptor.forClass(AgentTokenUsageParseResult.class);
        verify(txService).persistCapturedUsage(
                eq(run.getId()),
                eq(execution.getId()),
                eq("codex"),
                resultCaptor.capture()
        );

        AgentTokenUsageParseResult result = resultCaptor.getValue();
        assertTrue(result.usage().known());
        assertEquals(12, result.usage().inputTokens());
        assertEquals(7, result.usage().outputTokens());
        assertEquals(19, result.usage().totalTokens());
        assertEquals("stdout:legacy.agent", result.source());
    }
}
