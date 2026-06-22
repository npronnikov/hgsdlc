package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class QwenAgentLogParser implements AgentLogParser {
    private final ObjectMapper objectMapper;

    public QwenAgentLogParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return true;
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

    private void appendLine(StringBuilder output, String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(trimmed);
            String extracted = extractStreamText(root);
            if (extracted != null && !extracted.isEmpty()) {
                output.append(extracted);
            }
        } catch (JsonProcessingException ex) {
            output.append(line).append('\n');
        }
    }

    private String extractStreamText(JsonNode root) {
        if (root == null || root.isMissingNode() || root.isNull()) {
            return "";
        }
        String type = root.path("type").asText("");
        if ("stream_event".equals(type)) {
            return extractStreamEventText(root.path("event"));
        }
        if ("message".equals(type) || "assistant".equals(type)) {
            return extractMessageText(root);
        }
        if ("result".equals(type)) {
            return extractFirstText(root.path("result"), root.path("output_text"), root.path("text"));
        }
        if ("error".equals(type)) {
            return extractFirstText(root.path("message"), root.path("error"));
        }
        return "";
    }

    private String extractMessageText(JsonNode root) {
        JsonNode message = root.has("message") ? root.path("message") : root;
        JsonNode content = message.path("content");
        if (content.isArray()) {
            StringBuilder output = new StringBuilder();
            for (JsonNode block : content) {
                String blockType = block.path("type").asText("");
                if ("tool_use".equals(blockType) || "tool_result".equals(blockType)) {
                    continue;
                }
                String text = extractFirstText(
                        block.path("thinking"),
                        block.path("text"),
                        block.path("content"),
                        block.path("output_text"),
                        block.path("result")
                );
                if (!text.isEmpty()) {
                    output.append(text);
                    if (text.charAt(text.length() - 1) != '\n') {
                        output.append('\n');
                    }
                }
            }
            return output.toString();
        }
        String text = extractFirstText(root.path("text"), root.path("content"), root.path("output_text"), root.path("message"));
        return text.isEmpty() ? "" : text + '\n';
    }

    private String extractStreamEventText(JsonNode event) {
        if (event == null || event.isMissingNode() || event.isNull()) {
            return "";
        }
        String eventType = event.path("type").asText("");
        return switch (eventType) {
            case "content_block_delta", "message_delta" -> extractDeltaText(event.path("delta"));
            case "content_block_start" -> extractContentBlockText(event.path("content_block"));
            default -> "";
        };
    }

    private String extractDeltaText(JsonNode delta) {
        if (delta == null || delta.isMissingNode() || delta.isNull()) {
            return "";
        }
        String deltaType = delta.path("type").asText("");
        if ("thinking_delta".equals(deltaType)) {
            return extractFirstText(delta.path("thinking"));
        }
        if ("text_delta".equals(deltaType)) {
            return extractFirstText(delta.path("text"));
        }
        return extractFirstText(
                delta.path("text"),
                delta.path("thinking"),
                delta.path("content"),
                delta.path("output_text"),
                delta.path("result")
        );
    }

    private String extractContentBlockText(JsonNode contentBlock) {
        if (contentBlock == null || contentBlock.isMissingNode() || contentBlock.isNull()) {
            return "";
        }
        String blockType = contentBlock.path("type").asText("");
        if ("thinking".equals(blockType)) {
            return extractFirstText(contentBlock.path("thinking"));
        }
        if ("text".equals(blockType)) {
            return extractFirstText(contentBlock.path("text"));
        }
        return extractFirstText(
                contentBlock.path("text"),
                contentBlock.path("thinking"),
                contentBlock.path("content")
        );
    }

    private String extractFirstText(JsonNode... nodes) {
        for (JsonNode node : nodes) {
            String value = extractText(node);
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private String extractText(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "";
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : node) {
                sb.append(extractText(item));
            }
            return sb.toString();
        }
        if (node.isObject()) {
            return extractFirstText(node.path("text"), node.path("content"), node.path("message"), node.path("output_text"));
        }
        return "";
    }
}
