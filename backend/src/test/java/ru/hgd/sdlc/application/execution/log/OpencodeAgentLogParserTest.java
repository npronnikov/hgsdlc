package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class OpencodeAgentLogParserTest {
    private final OpencodeAgentLogParser parser = new OpencodeAgentLogParser(new ObjectMapper());

    @Test
    void supportsOnlyOpencode() {
        Assertions.assertTrue(parser.supports("opencode"));
        Assertions.assertFalse(parser.supports("codex"));
    }

    @Test
    void extractsAssistantTextAndSkipsServiceEvents() {
        String raw = """
                {"type":"step_start","part":{"type":"step-start"}}
                {"type":"text","part":{"type":"text","text":"Hello world"}}
                {"type":"step_finish","part":{"type":"step-finish","tokens":{"total":10,"input":8,"output":2}}}
                """;

        String parsed = parser.parseChunk(raw);

        Assertions.assertEquals("Hello world\n", parsed);
    }

    @Test
    void passesThroughNonJsonLines() {
        Assertions.assertEquals("plain log line\n", parser.parseChunk("plain log line\n"));
    }
}
