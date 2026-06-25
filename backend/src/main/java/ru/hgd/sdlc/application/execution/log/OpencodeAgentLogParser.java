package ru.hgd.sdlc.application.execution.log;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

/**
 * Парсер stdout OpenCode CLI (режим {@code --format json}).
 *
 * <p>Схема событий сверена с opencode 1.17.9: каждая строка — JSON-объект с полем {@code type}.
 * Текст ассистента приходит в событиях {@code type=="text"} в поле {@code part.text}.
 * Служебные события ({@code step_start}, {@code step_finish}, tool-события) в человекочитаемый
 * лог не выводятся. Строки, не являющиеся JSON, отдаются как есть.
 */
public final class OpencodeAgentLogParser implements AgentLogParser {
    private final ObjectMapper objectMapper;

    public OpencodeAgentLogParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return "opencode".equals(TextUtil.normalize(codingAgent));
    }

    @Override
    public String parseChunk(String rawChunk) {
        if (rawChunk == null || rawChunk.isEmpty()) {
            return "";
        }
        StringBuilder output = new StringBuilder();
        int start = 0;
        while (start < rawChunk.length()) {
            int newline = rawChunk.indexOf('\n', start);
            int end = newline >= 0 ? newline : rawChunk.length();
            appendLine(output, rawChunk.substring(start, end));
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
        if (trimmed.charAt(0) != '{') {
            output.append(line).append('\n');
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(trimmed);
            if (!"text".equals(root.path("type").asText(""))) {
                return;
            }
            String text = root.path("part").path("text").asText("");
            if (text.isEmpty()) {
                text = root.path("text").asText("");
            }
            if (!text.isEmpty()) {
                output.append(text);
                if (text.charAt(text.length() - 1) != '\n') {
                    output.append('\n');
                }
            }
        } catch (JsonProcessingException ex) {
            output.append(line).append('\n');
        }
    }
}
