package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

public final class CodexAgentLogParser implements AgentLogParser {
    private final ObjectMapper objectMapper;

    public CodexAgentLogParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return "codex".equals(TextUtil.normalize(codingAgent));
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
            String extracted = extractCodexText(root);
            if (extracted != null && !extracted.isEmpty()) {
                output.append(extracted);
            }
        } catch (JsonProcessingException ex) {
            output.append(line).append('\n');
        }
    }

    private String extractCodexText(JsonNode root) {
        if (root == null || root.isMissingNode() || root.isNull()) {
            return "";
        }
        String type = root.path("type").asText("");
        if ("item.completed".equals(type)) {
            return extractCompletedItemText(root.path("item"));
        }
        if ("message".equals(type) || "assistant".equals(type)) {
            return extractMessageText(root);
        }
        if ("error".equals(type)) {
            return extractFirstText(root.path("message"), root.path("error"));
        }
        return extractFirstText(root.path("message"), root.path("error"));
    }

    private String extractCompletedItemText(JsonNode item) {
        if (item == null || item.isMissingNode() || item.isNull()) {
            return "";
        }
        String itemType = item.path("type").asText("");
        if ("reasoning".equals(itemType) || "agent_message".equals(itemType)) {
            String text = extractFirstText(item.path("text"), item.path("content"), item.path("message"), item.path("summary"));
            return text.isEmpty() ? "" : text + '\n';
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
                        block.path("text"),
                        block.path("thinking"),
                        block.path("content"),
                        block.path("output_text"),
                        block.path("summary")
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
