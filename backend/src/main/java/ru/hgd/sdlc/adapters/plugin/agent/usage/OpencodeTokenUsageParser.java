package ru.hgd.sdlc.adapters.plugin.agent.usage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseRequest;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParser;
import ru.hgd.sdlc.application.execution.usage.TokenUsageParserSupport;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;

/**
 * Парсер token usage для OpenCode CLI (режим {@code --format json}).
 *
 * <p>Схема сверена с opencode 1.17.9: события {@code type=="step_finish"} содержат
 * {@code part.tokens{total,input,output,reasoning,cache{...}}}. Берётся последнее такое событие
 * в потоке. Если ни одного нет — корректный «unavailable» без падения.
 */
@Component
public class OpencodeTokenUsageParser implements AgentTokenUsageParser {
    private final ObjectMapper objectMapper;

    public OpencodeTokenUsageParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return "opencode".equals(TextUtil.normalize(codingAgent));
    }

    @Override
    public AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request) {
        AgentTokenUsageParseResult stdout = parseStream(request.stdout(), "stdout");
        if (stdout.usage().known()) {
            return stdout;
        }
        AgentTokenUsageParseResult stderr = parseStream(request.stderr(), "stderr");
        if (stderr.usage().known()) {
            return stderr;
        }
        return new AgentTokenUsageParseResult(
                TokenUsage.unknown(), "unavailable", List.of("OpenCode token usage not found"));
    }

    private AgentTokenUsageParseResult parseStream(String raw, String sourceName) {
        if (raw == null || raw.isBlank()) {
            return new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
        }
        TokenUsage lastUsage = null;
        for (String line : raw.split("\\R")) {
            String trimmed = line == null ? "" : line.trim();
            if (trimmed.isEmpty() || trimmed.charAt(0) != '{') {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(trimmed);
                if (!"step_finish".equals(root.path("type").asText(""))) {
                    continue;
                }
                JsonNode tokens = root.path("part").path("tokens");
                if (tokens.isObject() && !tokens.isEmpty()) {
                    TokenUsage usage = TokenUsageParserSupport.parseStatsModelsUsage(tokens);
                    if (usage.known()) {
                        lastUsage = usage;
                    }
                }
            } catch (Exception ignored) {
                // не JSON-строка — пропускаем
            }
        }
        if (lastUsage != null) {
            return new AgentTokenUsageParseResult(lastUsage, sourceName + ":step_finish.part.tokens", List.of());
        }
        return new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
    }
}
