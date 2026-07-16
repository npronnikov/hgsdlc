package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class AcpAgentLogParserTest {
    private final AcpAgentLogParser parser = new AcpAgentLogParser(new ObjectMapper());

    @Test
    void parseChunkKeepsCompletedAcpLineWhenChunkEndsWithPartialLine() {
        String parsed = parser.parseChunk("""
                {"type":"agent_message_chunk","data":{"text":"hello"}}
                {"type":"agent_message_chunk","data":
                """);

        Assertions.assertTrue(parsed.startsWith("hello"));
        Assertions.assertTrue(parsed.contains("{\"type\":\"agent_message_chunk\",\"data\":"));
    }

    @Test
    void parseChunkRendersRepeatedToolCallUpdates() {
        String parsed = parser.parseChunk("""
                {"type":"tool_call_update","data":{"tool_call_id":"tool-1","status":"running"}}
                {"type":"tool_call_update","data":{"tool_call_id":"tool-1","status":"completed"}}
                """);

        Assertions.assertTrue(parsed.contains("[tool] tool-1 - running"));
        Assertions.assertTrue(parsed.contains("[tool] tool-1 - completed"));
    }

    @Test
    void parseChunkRendersErrorLines() {
        String parsed = parser.parseChunk("""
                {"type":"error","data":{"message":"model failed"}}
                """);

        Assertions.assertEquals("[error] model failed\n", parsed);
    }
}
