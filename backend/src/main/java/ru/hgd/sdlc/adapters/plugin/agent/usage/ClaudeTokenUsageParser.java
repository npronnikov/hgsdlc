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
public class ClaudeTokenUsageParser implements AgentTokenUsageParser {
    private final ObjectMapper objectMapper;

    public ClaudeTokenUsageParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return "claude".equals(TextUtil.normalize(codingAgent));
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
        return new AgentTokenUsageParseResult(TokenUsage.unknown(), "unavailable", List.of("Claude token usage not found"));
    }

    private AgentTokenUsageParseResult parseStream(String raw, String sourceName) {
        if (raw == null || raw.isBlank()) {
            return new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
        }
        AgentTokenUsageParseResult lastKnownUsage = null;
        for (String line : raw.split("\\R")) {
            String trimmed = line == null ? "" : line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(trimmed);
                AgentTokenUsageParseResult candidate = resolveUsage(root, sourceName);
                if (candidate != null && candidate.usage().known()) {
                    lastKnownUsage = candidate;
                }
            } catch (Exception ignored) {
            }
        }
        return lastKnownUsage != null
                ? lastKnownUsage
                : new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
    }

    private AgentTokenUsageParseResult resolveUsage(JsonNode root, String sourceName) {
        String type = root.path("type").asText("");

        TokenUsage parsed = TokenUsageParserSupport.parseOpenAiUsage(root.path("usage"));
        if (parsed.known()) {
            String source = "result".equals(type) ? sourceName + ":result.usage" : sourceName + ":" + type + ".usage";
            return new AgentTokenUsageParseResult(parsed, source, List.of());
        }

        parsed = TokenUsageParserSupport.parseOpenAiUsage(root.path("message").path("usage"));
        if (parsed.known()) {
            return new AgentTokenUsageParseResult(parsed, sourceName + ":message.usage", List.of());
        }

        parsed = TokenUsageParserSupport.parseOpenAiUsage(root.path("result").path("usage"));
        if (parsed.known()) {
            return new AgentTokenUsageParseResult(parsed, sourceName + ":result.usage", List.of());
        }

        JsonNode event = root.path("event");
        String eventType = event.path("type").asText("");

        parsed = TokenUsageParserSupport.parseOpenAiUsage(event.path("usage"));
        if (parsed.known()) {
            String source = eventType.isBlank() ? sourceName + ":event.usage" : sourceName + ":event." + eventType + ".usage";
            return new AgentTokenUsageParseResult(parsed, source, List.of());
        }

        parsed = TokenUsageParserSupport.parseOpenAiUsage(event.path("message").path("usage"));
        if (parsed.known()) {
            String source = eventType.isBlank()
                    ? sourceName + ":event.message.usage"
                    : sourceName + ":event." + eventType + ".message.usage";
            return new AgentTokenUsageParseResult(parsed, source, List.of());
        }

        return null;
   }
}
