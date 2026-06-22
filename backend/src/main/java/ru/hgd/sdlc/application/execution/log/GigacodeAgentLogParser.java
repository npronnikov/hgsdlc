package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

public final class GigacodeAgentLogParser implements AgentLogParser {
    private final ObjectMapper objectMapper;

    public GigacodeAgentLogParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return "gigacode".equals(TextUtil.normalize(codingAgent));
    }

    @Override
    public String parseChunk(String rawChunk) {
        StringBuilder output = new StringBuilder();
        int start = 0;
        while (start < rawChunk.length()) {
            int newline = rawChunk.indexOf('\n', start);
            int end = newline >= 0 ? newline : rawChunk.length();
            String line = rawChunk.substring(start, end);
            ExtractedLine extracted = extractLine(line);
            if (!extracted.text().isEmpty()
                    && !alreadyPresent(output, extracted.body(), extracted.result())) {
                output.append(extracted.text());
            }
            if (newline < 0) {
                break;
            }
            start = newline + 1;
        }
        return output.toString();
    }

    private ExtractedLine extractLine(String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            return ExtractedLine.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(trimmed);
            String extracted = sanitizeExtractedText(extractGigacodeText(root));
            String body = sanitizeBody(extractGigacodeBody(root));
            return new ExtractedLine(
                    extracted,
                    body,
                    "result".equals(root.path("type").asText(""))
            );
        } catch (JsonProcessingException ex) {
            return new ExtractedLine(line + '\n', line, false);
        }
    }

    private String extractGigacodeText(JsonNode root) {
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
            return appendNewline(extractFirstText(root.path("result"), root.path("output_text"), root.path("text")));
        }
        if ("error".equals(type)) {
            return appendNewline(extractFirstText(root.path("message"), root.path("error")));
        }
        return "";
    }

    private String extractGigacodeBody(JsonNode root) {
        if (root == null || root.isMissingNode() || root.isNull()) {
            return "";
        }
        String type = root.path("type").asText("");
        if ("result".equals(type)) {
            return extractFirstText(root.path("result"), root.path("output_text"), root.path("text"));
        }
        if (!"message".equals(type) && !"assistant".equals(type)) {
            return "";
        }
        JsonNode message = root.has("message") ? root.path("message") : root;
        JsonNode content = message.path("content");
        if (!content.isArray()) {
            return "";
        }
        for (JsonNode block : content) {
            if ("text".equals(block.path("type").asText(""))) {
                return extractFirstText(block.path("text"));
            }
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
                String normalizedText = normalizeMessageText(text);
                if (!normalizedText.isEmpty()) {
                    output.append(appendNewline(normalizedText));
                }
            }
            return output.toString();
        }
        return appendNewline(normalizeMessageText(
                extractFirstText(root.path("text"), root.path("content"), root.path("output_text"), root.path("message"))
        ));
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

    private String appendNewline(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.charAt(value.length() - 1) == '\n' ? value : value + '\n';
    }

    private String stripTrailingNewline(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.charAt(value.length() - 1) == '\n' ? value.substring(0, value.length() - 1) : value;
    }

    private boolean alreadyPresent(StringBuilder output, String body, boolean result) {
        String normalizedBody = stripTrailingNewline(sanitizeBody(body));
        if (normalizedBody.isEmpty()) {
            return false;
        }
        String rendered = stripTrailingNewline(output.toString());
        if (rendered.endsWith(normalizedBody)) {
            return true;
        }
        return result && normalizedBody.equals(stripTrailingNewline(rendered));
    }

    private String sanitizeExtractedText(String value) {
        String sanitized = removeThinkSuffix(value);
        if (sanitized == null || sanitized.trim().isEmpty()) {
            return "";
        }
        if (value != null && value.endsWith("\n") && !sanitized.endsWith("\n")) {
            return sanitized + '\n';
        }
        return sanitized;
    }

    private String sanitizeBody(String value) {
        String sanitized = removeThinkSuffix(value);
        if (sanitized == null || sanitized.trim().isEmpty()) {
            return "";
        }
        return sanitized.trim();
    }

    private String removeThinkSuffix(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.replace("</think>", "");
    }

    private String normalizeMessageText(String value) {
        String sanitized = removeThinkSuffix(value);
        if (sanitized == null || sanitized.trim().isEmpty()) {
            return "";
        }
        return sanitized.trim();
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

    private record ExtractedLine(String text, String body, boolean result) {
        private static ExtractedLine empty() {
            return new ExtractedLine("", "", false);
        }
    }
}
