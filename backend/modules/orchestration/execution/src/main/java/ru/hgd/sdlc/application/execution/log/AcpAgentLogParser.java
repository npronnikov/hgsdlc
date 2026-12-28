package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.io.JsonEOFException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.domain.shared.ValidationException;

public final class AcpAgentLogParser implements AgentLogParser {
    private final ObjectMapper objectMapper;

    public AcpAgentLogParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return true;
    }

    public boolean looksLikeAcp(String rawChunk) {
        int start = 0;
        while (start < rawChunk.length()) {
            int newline = rawChunk.indexOf('\n', start);
            int end = newline >= 0 ? newline : rawChunk.length();
            String line = rawChunk.substring(start, end).trim();
            if (!line.isEmpty()) {
                return isAcpLine(line);
            }
            if (newline < 0) {
                break;
            }
            start = newline + 1;
        }
        return false;
    }

    @Override
    public String parseChunk(String rawChunk) {
        StringBuilder output = new StringBuilder();
        int start = 0;
        while (start < rawChunk.length()) {
            int newline = rawChunk.indexOf('\n', start);
            int end = newline >= 0 ? newline : rawChunk.length();
            String line = rawChunk.substring(start, end);
            appendLine(output, line);
            if (newline < 0) {
                break;
            }
            start = newline + 1;
        }
        return output.toString();
    }

    private boolean isAcpLine(String line) {
        try {
            return isAcpEvent(objectMapper.readTree(line));
        } catch (JsonProcessingException ex) {
            return false;
        }
    }

    private static boolean isAcpEvent(JsonNode event) {
        return switch (event.path("type").asText("")) {
            case "agent_message_chunk", "agent_thought_chunk", "tool_call", "tool_call_update",
                    "token_usage", "turn_usage", "done", "error" -> true;
            default -> false;
        };
    }

    /**
     * Choose the parser per record: a warning before an ACP record must not cause
     * the rest of the disk buffer to be interpreted as a different protocol.
     */
    public String parseSnapshot(String raw, AgentLogParser fallback, boolean continuingLine, boolean running,
                                ClaudeAgentLogParser.State state) {
        var output = new StringBuilder();
        var other = new StringBuilder();
        for (var lines = raw.lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            if (line.isBlank()) continue;
            if (!line.stripLeading().startsWith("{")) {
                other.append(line).append('\n');
                continue;
            }
            JsonNode event;
            try {
                event = objectMapper.readTree(line);
            } catch (JsonProcessingException ex) {
                if (lines.hasNext() || raw.endsWith("\n") || raw.endsWith("\r")) {
                    throw new ValidationException("Invalid agent log record");
                }
                // A live fragment is retried on the next poll. After a crash it is the final output.
                if (!running) {
                    flushOther(output, fallback, other, state);
                    output.append(interruptedMessage(line, ex));
                }
                break;
            }
            if (!isAcpEvent(event) || (!event.has("data") && event.path("type").asText().equals("error"))) {
                other.append(line).append('\n');
                continue;
            }
            flushOther(output, fallback, other, state);
            appendEvent(output, line, event, continuingLine);
        }
        flushOther(output, fallback, other, state);
        return output.toString();
    }

    // Recover only the display text of a cut-off ACP message, never raw metadata or tool input.
    // The usual output mask still runs across this fragment and the preceding message chunks.
    private String interruptedMessage(String line, JsonProcessingException failure) {
        String incomplete = "[incomplete agent log record]";
        if (!(failure instanceof JsonEOFException eof) || eof.getProcessor() == null) return incomplete;
        // ACP carries either a scalar data string or one object containing the text.
        var context = eof.getProcessor().getParsingContext();
        if (!context.inObject() || context.getNestingDepth() > 2) return incomplete;
        String quote = eof.getTokenBeingDecoded() == JsonToken.VALUE_STRING ? "\"" : "";
        try {
            var event = objectMapper.readTree(line + quote + "}".repeat(context.getNestingDepth()));
            String type = event.path("type").asText();
            if ("agent_message_chunk".equals(type) || "agent_thought_chunk".equals(type)) {
                String fragment = text(event.path("data"));
                if (!fragment.isEmpty()) return fragment;
            }
        } catch (JsonProcessingException ignored) {
            // A partial escape sequence, for example, cannot be decoded safely.
        }
        return incomplete;
    }

    private static void flushOther(StringBuilder output, AgentLogParser fallback, StringBuilder other,
                                   ClaudeAgentLogParser.State state) {
        if (other.isEmpty()) return;
        output.append(fallback instanceof ClaudeAgentLogParser claude
                ? claude.parseChunk(other.toString(), state) : fallback.parseChunk(other.toString()));
        other.setLength(0);
    }

    private void appendLine(StringBuilder output, String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        try {
            appendEvent(output, line, objectMapper.readTree(trimmed), false);
        } catch (JsonProcessingException ex) {
            output.append(line).append('\n');
        }
    }

    private void appendEvent(StringBuilder output, String line, JsonNode root, boolean continuingLine) {
        String type = root.path("type").asText("");
        JsonNode data = root.path("data");
        switch (type) {
            case "agent_message_chunk", "agent_thought_chunk" -> output.append(text(data));
            case "tool_call" -> appendToolCall(output, data, continuingLine);
            case "tool_call_update" -> appendToolCallUpdate(output, data, continuingLine);
            case "token_usage", "turn_usage" -> { }
            case "done", "error" -> appendStatus(output, type, text(data), continuingLine);
            default -> output.append(line).append('\n');
        }
    }

    private void appendToolCall(StringBuilder output, JsonNode data, boolean continuingLine) {
        String title = firstNonBlank(data.path("title").asText(null), data.path("kind").asText(null), data.path("tool_call_id").asText(null));
        String status = data.path("status").asText("");
        appendStatus(output, "tool", status.isBlank() ? title : title + " - " + status, continuingLine);
    }

    private void appendToolCallUpdate(StringBuilder output, JsonNode data, boolean continuingLine) {
        String toolCallId = data.path("tool_call_id").asText("");
        String status = data.path("status").asText("");
        String label = toolCallId.isBlank() ? status : toolCallId + " - " + status;
        appendStatus(output, "tool", label, continuingLine);
    }

    private void appendStatus(StringBuilder output, String label, String text, boolean continuingLine) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (output.isEmpty() ? continuingLine : output.charAt(output.length() - 1) != '\n'
                && output.charAt(output.length() - 1) != '\r') {
            output.append('\n');
        }
        output.append('[').append(label).append("] ").append(text);
        if (text.charAt(text.length() - 1) != '\n') {
            output.append('\n');
        }
    }

    private String text(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "";
        }
        if (node.isTextual()) {
            return node.asText();
        }
        // A fragment containing just a space or newline is still part of the message.
        String fragment = node.path("text").asText("");
        if (fragment.isEmpty()) fragment = node.path("content").asText("");
        return fragment.isEmpty() ? node.path("message").asText("") : fragment;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }
}
