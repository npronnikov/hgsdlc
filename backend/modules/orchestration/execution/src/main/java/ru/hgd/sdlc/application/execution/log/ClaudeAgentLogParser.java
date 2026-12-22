package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

public final class ClaudeAgentLogParser implements AgentLogParser {
    private final ObjectMapper objectMapper;

    public ClaudeAgentLogParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return "claude".equals(TextUtil.normalize(codingAgent));
    }

    /** One stream, never shared by separate requests or attempts. */
    public static final class State {
        private String lastOutput = "";

        public State copy() {
            var state = new State();
            state.lastOutput = lastOutput;
            return state;
        }

        public int retainedChars() {
            return lastOutput.length();
        }
    }

    @Override
    public String parseChunk(String rawChunk) {
        return parseChunk(rawChunk, new State());
    }

    String parseChunk(String rawChunk, State state) {
        StringBuilder output = new StringBuilder();
        int start = 0;
        while (start < rawChunk.length()) {
            int newline = rawChunk.indexOf('\n', start);
            int end = newline >= 0 ? newline : rawChunk.length();
            String line = rawChunk.substring(start, end);
            ExtractedLine extracted = extractLine(line);
            if (!extracted.text().isEmpty()
                    && (!extracted.result() || !extracted.body().equals(stripTrailingNewline(state.lastOutput)))) {
                output.append(extracted.text());
                state.lastOutput = extracted.body();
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
            String extracted = extractClaudeText(root);
            String body = extractClaudeBody(root);
            return new ExtractedLine(
                    extracted == null ? "" : extracted,
                    body == null ? "" : body,
                    "result".equals(root.path("type").asText(""))
            );
        } catch (JsonProcessingException ex) {
            return new ExtractedLine(line + '\n', line, false);
        }
    }

    private String extractClaudeText(JsonNode root) {
        if (root == null || root.isMissingNode() || root.isNull()) {
            return "";
        }
        String type = root.path("type").asText("");
        if ("assistant".equals(type)) {
            return extractAssistantMessage(root.path("message"));
        }
        if ("result".equals(type)) {
            return prefixLine("Result", extractFirstText(root.path("result"), root.path("message"), root.path("error")));
        }
        if ("error".equals(type)) {
            return appendNewline(extractFirstText(root.path("message"), root.path("error")));
        }
        return "";
    }

    private String extractAssistantMessage(JsonNode message) {
        JsonNode content = message.path("content");
        if (!content.isArray()) {
            return "";
        }
        StringBuilder output = new StringBuilder();
        for (JsonNode block : content) {
            String blockType = block.path("type").asText("");
            if ("thinking".equals(blockType)) {
                output.append(prefixLine("Thinking", extractFirstText(block.path("thinking"))));
            } else if ("text".equals(blockType)) {
                output.append(prefixLine("Assistant", extractFirstText(block.path("text"))));
            } else if ("tool_use".equals(blockType)) {
                output.append(appendNewline(extractToolUseAction(block)));
            }
        }
        return output.toString();
    }

    private String extractToolUseAction(JsonNode block) {
        String name = block.path("name").asText("");
        JsonNode input = block.path("input");
        String description = extractFirstText(input.path("description"));
        String command = extractFirstText(input.path("command"));
        String filePath = extractFirstText(input.path("file_path"));

        if ("Bash".equals(name)) {
            StringBuilder sb = new StringBuilder();
            if (!description.isEmpty()) {
                sb.append("Bash: ").append(description);
            } else {
                sb.append("Bash");
            }
            if (!command.isEmpty()) {
                sb.append('\n').append("$ ").append(command);
            }
            return sb.toString();
        }
        if ("Read".equals(name)) {
            return filePath.isEmpty() ? "Read" : "Read: " + filePath;
        }
        if ("Write".equals(name)) {
            return filePath.isEmpty() ? "Write" : "Write: " + filePath;
        }
        if ("Edit".equals(name) || "NotebookEdit".equals(name)) {
            return filePath.isEmpty() ? name : name + ": " + filePath;
        }
        if ("TodoWrite".equals(name)) {
            return "Update todo list";
        }
        if (!description.isEmpty()) {
            return name.isEmpty() ? description : name + ": " + description;
        }
        return name;
    }

    private String appendNewline(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.charAt(value.length() - 1) == '\n' ? value : value + '\n';
    }

    private String prefixLine(String prefix, String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return appendNewline(prefix + ": " + value);
    }

    private String extractClaudeBody(JsonNode root) {
        if (root == null || root.isMissingNode() || root.isNull()) {
            return "";
        }
        String type = root.path("type").asText("");
        if ("result".equals(type)) {
            return extractFirstText(root.path("result"), root.path("message"), root.path("error"));
        }
        if (!"assistant".equals(type)) {
            return "";
        }
        JsonNode content = root.path("message").path("content");
        if (!content.isArray()) {
            return "";
        }
        for (JsonNode block : content) {
            String blockType = block.path("type").asText("");
            if ("text".equals(blockType)) {
                return extractFirstText(block.path("text"));
            }
        }
        return "";
    }

    private String stripTrailingNewline(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.charAt(value.length() - 1) == '\n' ? value.substring(0, value.length() - 1) : value;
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
