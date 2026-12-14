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
        AgentTokenUsageParseResult stdoutResult = parseStream(request.stdout(), "stdout");
        if (stdoutResult.usage().known()) {
            return stdoutResult;
        }
        AgentTokenUsageParseResult stderrResult = parseStream(request.stderr(), "stderr");
        if (stderrResult.usage().known()) {
            return stderrResult;
        }
        return new AgentTokenUsageParseResult(TokenUsage.unknown(), "unavailable", List.of("Gigacode token usage not found"));
    }

    private AgentTokenUsageParseResult parseStream(String raw, String sourceName) {
        if (raw == null || raw.isBlank()) {
            return new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
        }
        AgentTokenUsageParseResult lastKnownOpenAiUsage = null;
        AgentTokenUsageParseResult lastKnownStatsUsage = null;
        for (String line : raw.split("\\R")) {
            String trimmed = line == null ? "" : line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(trimmed);
                AgentTokenUsageParseResult openAiUsage = resolveOpenAiUsage(root, sourceName);
                if (openAiUsage != null && openAiUsage.usage().known()) {
                    lastKnownOpenAiUsage = openAiUsage;
                }
                AgentTokenUsageParseResult statsUsage = resolveStatsUsage(root, sourceName);
                if (statsUsage != null && statsUsage.usage().known()) {
                    lastKnownStatsUsage = statsUsage;
                }
            } catch (Exception ignored) {
            }
        }
        if (lastKnownOpenAiUsage != null) {
            return lastKnownOpenAiUsage;
        }
        if (lastKnownStatsUsage != null) {
            return lastKnownStatsUsage;
        }
        return new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
    }

    private AgentTokenUsageParseResult resolveOpenAiUsage(JsonNode root, String sourceName) {
        TokenUsage parsed = TokenUsageParserSupport.parseOpenAiUsage(root.path("usage"));
        if (parsed.known()) {
            return new AgentTokenUsageParseResult(parsed, sourceName + ":" + root.path("type").asText("usage") + ".usage", List.of());
        }

        parsed = TokenUsageParserSupport.parseOpenAiUsage(root.path("message").path("usage"));
        if (parsed.known()) {
            return new AgentTokenUsageParseResult(parsed, sourceName + ":message.usage", List.of());
        }

        parsed = TokenUsageParserSupport.parseOpenAiUsage(root.path("result").path("usage"));
        if (parsed.known()) {
            return new AgentTokenUsageParseResult(parsed, sourceName + ":result.usage", List.of());
        }

        return null;
    }

    private AgentTokenUsageParseResult resolveStatsUsage(JsonNode root, String sourceName) {
        JsonNode models = root.path("stats").path("models");
        if ((!models.isArray() || models.isEmpty()) && root.path("result").has("stats")) {
            models = root.path("result").path("stats").path("models");
        }
        if (models.isArray() && !models.isEmpty()) {
            TokenUsage parsed = TokenUsageParserSupport.parseStatsModelsUsage(models.get(0).path("tokens"));
            if (parsed.known()) {
                return new AgentTokenUsageParseResult(parsed, sourceName + ":stats.models.tokens", List.of());
            }
        }
        return null;
    }
}
