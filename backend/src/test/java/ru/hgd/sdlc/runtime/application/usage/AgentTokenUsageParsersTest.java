package ru.hgd.sdlc.runtime.application.usage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.agent.usage.ClaudeTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.CodexTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.FallbackTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.GigacodeTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.OpencodeTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.QwenTokenUsageParser;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseRequest;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;

class AgentTokenUsageParsersTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void opencodeParserExtractsStepFinishTokens() {
        OpencodeTokenUsageParser parser = new OpencodeTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "opencode",
                """
                {"type":"step_start","part":{"type":"step-start"}}
                {"type":"text","part":{"type":"text","text":"PONG"}}
                {"type":"step_finish","part":{"type":"step-finish","reason":"stop","tokens":{"total":6936,"input":6844,"output":2,"reasoning":90,"cache":{"write":0,"read":0}},"cost":0}}
                """,
                "",
                0,
                "ses_1"
        ));

        Assertions.assertTrue(result.usage().known());
        Assertions.assertEquals(6844, result.usage().inputTokens());
        Assertions.assertEquals(2, result.usage().outputTokens());
        Assertions.assertEquals(6936, result.usage().totalTokens());
        Assertions.assertEquals("stdout:step_finish.part.tokens", result.source());
    }

    @Test
    void codexParserExtractsTurnCompletedUsage() {
        CodexTokenUsageParser parser = new CodexTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "codex",
                """
                {"type":"turn.completed","usage":{"input_tokens":120,"output_tokens":45,"cached_input_tokens":8,"cache_creation_input_tokens":2,"cache_read_input_tokens":6,"reasoning_output_tokens":9,"total_tokens":165}}
                """,
                "",
                0,
                "session-1"
        ));

        Assertions.assertTrue(result.usage().known());
        Assertions.assertEquals(120, result.usage().inputTokens());
        Assertions.assertEquals(45, result.usage().outputTokens());
        Assertions.assertEquals(165, result.usage().totalTokens());
        Assertions.assertEquals("stdout:turn.completed.usage", result.source());
    }

    @Test
    void claudeParserExtractsResultMessageUsage() {
        ClaudeTokenUsageParser parser = new ClaudeTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "claude",
                """
                {"type":"result","usage":{"input_tokens":210,"output_tokens":80,"cache_creation_input_tokens":13,"cache_read_input_tokens":21}}
                """,
                "",
                0,
                null
        ));

        Assertions.assertTrue(result.usage().known());
        Assertions.assertEquals(210, result.usage().inputTokens());
        Assertions.assertEquals(80, result.usage().outputTokens());
        Assertions.assertEquals(290, result.usage().totalTokens());
        Assertions.assertEquals("stdout:result.usage", result.source());
    }

    @Test
    void claudeParserPrefersFinalResultUsageOverEarlyMessageUsage() {
        ClaudeTokenUsageParser parser = new ClaudeTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "claude",
                """
                {"type":"assistant","message":{"usage":{"input_tokens":5,"output_tokens":8,"cache_creation_input_tokens":28207}}}
                {"type":"stream_event","event":{"type":"message_delta","usage":{"input_tokens":1,"output_tokens":545,"cache_read_input_tokens":104716,"cache_creation_input_tokens":412}}}
                {"type":"result","usage":{"input_tokens":68,"output_tokens":23489,"cache_read_input_tokens":3432742,"cache_creation_input_tokens":143613}}}
                """,
                "",
                0,
                "session-1"
        ));

        Assertions.assertTrue(result.usage().known());
        Assertions.assertEquals(68, result.usage().inputTokens());
        Assertions.assertEquals(23489, result.usage().outputTokens());
        Assertions.assertEquals(3432742, result.usage().cacheReadInputTokens());
        Assertions.assertEquals(143613, result.usage().cacheCreationInputTokens());
        Assertions.assertEquals(23557, result.usage().totalTokens());
        Assertions.assertEquals("stdout:result.usage", result.source());
    }

    @Test
    void qwenParserReturnsUnknownWhenStatsMissing() {
        QwenTokenUsageParser parser = new QwenTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "qwen",
                """
                {"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"hello"}}}
                """,
                "",
                0,
                null
        ));

        Assertions.assertFalse(result.usage().known());
        Assertions.assertFalse(result.warnings().isEmpty());
    }

    @Test
    void qwenParserExtractsUsageFromMessageAndResultRecords() {
        QwenTokenUsageParser parser = new QwenTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "qwen",
                """
                {"type":"assistant","message":{"usage":{"input_tokens":210,"output_tokens":80,"cache_read_input_tokens":21,"total_tokens":290}}}
                {"type":"result","usage":{"input_tokens":259447,"output_tokens":3791,"cache_read_input_tokens":226112,"total_tokens":263238}}
                """,
                "",
                0,
                "session-1"
        ));

        Assertions.assertTrue(result.usage().known());
        Assertions.assertEquals(259447, result.usage().inputTokens());
        Assertions.assertEquals(3791, result.usage().outputTokens());
        Assertions.assertEquals(226112, result.usage().cacheReadInputTokens());
        Assertions.assertEquals(263238, result.usage().totalTokens());
        Assertions.assertEquals("stdout:result.usage", result.source());
    }

    @Test
    void gigacodeParserDelegatesToDedicatedStrategy() {
        GigacodeTokenUsageParser parser = new GigacodeTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "gigacode",
                """
                {"type":"result","stats":{"models":[{"tokens":{"input":12,"output":7,"total":19}}]}}
                """,
                "",
                0,
                null
        ));

        Assertions.assertTrue(result.usage().known());
        Assertions.assertEquals(12, result.usage().inputTokens());
        Assertions.assertEquals(7, result.usage().outputTokens());
        Assertions.assertEquals(19, result.usage().totalTokens());
    }

    @Test
    void gigacodeParserPrefersFinalResultUsageOverAssistantUsage() {
        GigacodeTokenUsageParser parser = new GigacodeTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "gigacode",
                """
                {"type":"assistant","message":{"usage":{"input_tokens":48004,"output_tokens":150,"cache_read_input_tokens":0,"total_tokens":48154}}}
                {"type":"result","usage":{"input_tokens":660582,"output_tokens":5300,"cache_read_input_tokens":0,"total_tokens":665882}}
                """,
                "",
                0,
                "session-1"
        ));

        Assertions.assertTrue(result.usage().known());
        Assertions.assertEquals(660582, result.usage().inputTokens());
        Assertions.assertEquals(5300, result.usage().outputTokens());
        Assertions.assertEquals(665882, result.usage().totalTokens());
        Assertions.assertEquals("stdout:result.usage", result.source());
    }

    @Test
    void gigacodeParserIgnoresZeroUsageMessagesAndUsesFinalResultUsageFromRealStdout() {
        GigacodeTokenUsageParser parser = new GigacodeTokenUsageParser(objectMapper);

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "gigacode",
                """
                {"type":"assistant","message":{"type":"message","role":"assistant","content":[{"type":"text","text":"\\n\\n"}],"usage":{"input_tokens":0,"output_tokens":0}}}
                {"type":"assistant","message":{"type":"message","role":"assistant","content":[{"type":"text","text":"Now let me dig into key files — the AppShell (likely layout), the main config, and the build file for version info:\\n\\n"}],"usage":{"input_tokens":0,"output_tokens":0}}}
                {"type":"result","subtype":"success","result":"I now have a complete picture.","usage":{"input_tokens":571450,"output_tokens":5079,"cache_read_input_tokens":0,"total_tokens":576529},"permission_denials":[]}
                """,
                "",
                0,
                "session-1"
        ));

        Assertions.assertTrue(result.usage().known());
        Assertions.assertEquals(571450, result.usage().inputTokens());
        Assertions.assertEquals(5079, result.usage().outputTokens());
        Assertions.assertEquals(576529, result.usage().totalTokens());
        Assertions.assertEquals("stdout:result.usage", result.source());
    }

    @Test
    void fallbackParserAlwaysReturnsUnknown() {
        FallbackTokenUsageParser parser = new FallbackTokenUsageParser();

        AgentTokenUsageParseResult result = parser.parse(new AgentTokenUsageParseRequest(
                "unknown-agent",
                "raw stdout",
                "raw stderr",
                1,
                null
        ));

        Assertions.assertFalse(result.usage().known());
        Assertions.assertEquals("unavailable", result.source());
    }
}
