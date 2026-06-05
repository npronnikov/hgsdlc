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

@Component
public class GigacodeTokenUsageParser implements AgentTokenUsageParser {
    private final ObjectMapper objectMapper;

    public GigacodeTokenUsageParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return "gigacode".equals(TextUtil.normalize(codingAgent));
    }

    @Override
    public AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request) {
        if (request.stdout() == null || request.stdout().isBlank()) {
            return new AgentTokenUsageParseResult(TokenUsage.unknown(), "unavailable", List.of("Gigacode token usage stats.models not found"));
        }
        for (String line : request.stdout().split("\\R")) {
            String trimmed = line == null ? "" : line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(trimmed);
                JsonNode models = root.path("stats").path("models");
                if ((!models.isArray() || models.isEmpty()) && root.path("result").has("stats")) {
                    models = root.path("result").path("stats").path("models");
                }
                if (models.isArray() && !models.isEmpty()) {
                    TokenUsage parsed = TokenUsageParserSupport.parseStatsModelsUsage(models.get(0).path("tokens"));
                    if (parsed.known()) {
                        return new AgentTokenUsageParseResult(parsed, "stdout:stats.models.tokens", List.of());
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return new AgentTokenUsageParseResult(TokenUsage.unknown(), "unavailable", List.of("Gigacode token usage stats.models not found"));
    }
}
