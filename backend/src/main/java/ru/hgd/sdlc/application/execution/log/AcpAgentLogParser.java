package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.EventFormat;

public final class AcpAgentLogParser implements AgentLogParser {
    private final ObjectMapper objectMapper;

    public AcpAgentLogParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public EventFormat format() {
        return EventFormat.ACP;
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
            String type = objectMapper.readTree(line).path("type").asText("");
            return switch (type) {
                case "agent_message_chunk",
                        "agent_thought_chunk",
                        "tool_call",
                        "tool_call_update",
                        "token_usage",
                        "turn_usage",
                        "done",
                        "error" -> true;
                default -> false;
            };
        } catch (JsonProcessingException ex) {
            return false;
        }
    }

    private void appendLine(StringBuilder output, String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(trimmed);
            String type = root.path("type").asText("");
            JsonNode data = root.path("data");
            switch (type) {
                case "agent_message_chunk" -> output.append(text(data));
                case "agent_thought_chunk" -> output.append(text(data));
                case "tool_call" -> appendToolCall(output, data);
                case "tool_call_update" -> appendToolCallUpdate(output, data);
                case "token_usage", "turn_usage" -> {
                }
                case "done" -> appendStatus(output, "done", text(data));
                case "error" -> appendStatus(output, "error", text(data));
                default -> output.append(line).append('\n');
            }
        } catch (JsonProcessingException ex) {
            output.append(line).append('\n');
        }
    }

    private void appendToolCall(StringBuilder output, JsonNode data) {
        String title = firstNonBlank(data.path("title").asText(null), data.path("kind").asText(null), data.path("tool_call_id").asText(null));
        String status = data.path("status").asText("");
        appendStatus(output, "tool", status.isBlank() ? title : title + " - " + status);
    }

    private void appendToolCallUpdate(StringBuilder output, JsonNode data) {
        String toolCallId = data.path("tool_call_id").asText("");
        String status = data.path("status").asText("");
        String label = toolCallId.isBlank() ? status : toolCallId + " - " + status;
        appendStatus(output, "tool", label);
    }

    private void appendStatus(StringBuilder output, String label, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        ensureLineStart(output);
        output.append('[').append(label).append("] ").append(text);
        if (text.charAt(text.length() - 1) != '\n') {
            output.append('\n');
        }
    }

    private void ensureLineStart(StringBuilder output) {
        if (!output.isEmpty() && output.charAt(output.length() - 1) != '\n') {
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
        return firstNonBlank(
                node.path("text").asText(null),
                node.path("content").asText(null),
                node.path("message").asText(null)
        );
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
