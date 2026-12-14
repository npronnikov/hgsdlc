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
    void parseChunkHidesTokenUsageLines() {
        String parsed = parser.parseChunk("""
                {"type":"agent_message_chunk","data":"hello "}
                {"type":"token_usage","data":{"source":"acp:session/update.token_usage","usage":{"input_tokens":20364,"output_tokens":297,"cached_input_tokens":0,"cache_creation_input_tokens":0,"cache_read_input_tokens":64,"reasoning_output_tokens":0,"total_tokens":20661,"known":true,"known_node_executions":1,"missing_node_executions":0}}}
                {"type":"agent_message_chunk","data":"world"}
                """);

        Assertions.assertEquals("hello world", parsed);
    }

    @Test
    void looksLikeAcpTreatsTokenUsageAsAcpLine() {
        boolean acp = parser.looksLikeAcp("""
                {"type":"token_usage","data":{"source":"acp:session/update.token_usage","usage":{"input_tokens":20364,"output_tokens":297,"total_tokens":20661,"known":true}}}
                {"type":"agent_message_chunk","data":"visible"}
                """);

        Assertions.assertTrue(acp);
    }

    @Test
    void parseChunkRendersErrorLines() {
        String parsed = parser.parseChunk("""
                {"type":"error","data":{"message":"model failed"}}
                """);

        Assertions.assertEquals("[error] model failed\n", parsed);
    }
}
