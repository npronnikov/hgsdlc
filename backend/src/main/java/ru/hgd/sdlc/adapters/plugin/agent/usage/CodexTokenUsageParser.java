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
public class CodexTokenUsageParser implements AgentTokenUsageParser {
    private final ObjectMapper objectMapper;

    public CodexTokenUsageParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String codingAgent) {
        return "codex".equals(TextUtil.normalize(codingAgent));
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
        return new AgentTokenUsageParseResult(TokenUsage.unknown(), "unavailable", List.of("Codex token usage not found"));
    }

    private AgentTokenUsageParseResult parseStream(String raw, String sourceName) {
        if (raw == null || raw.isBlank()) {
            return new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
        }
        for (String line : raw.split("\\R")) {
            String trimmed = line == null ? "" : line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(trimmed);
                JsonNode usageNode = findTurnCompletedUsage(root);
                if (usageNode != null) {
                    return new AgentTokenUsageParseResult(
                            TokenUsageParserSupport.parseOpenAiUsage(usageNode),
                            sourceName + ":turn.completed.usage",
                            List.of()
                    );
                }
                AgentTokenUsageParseResult resultUsage = resolveResultUsage(root, sourceName);
                if (resultUsage != null && resultUsage.usage().known()) {
                    return resultUsage;
                }
                usageNode = findLastTokenUsage(root);
                if (usageNode != null) {
                    return new AgentTokenUsageParseResult(
                            TokenUsageParserSupport.parseOpenAiUsage(usageNode),
                            sourceName + ":token_count.info.last_token_usage",
                            List.of()
                    );
                }
            } catch (Exception ignored) {
            }
        }
        return new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
    }

    private JsonNode findTurnCompletedUsage(JsonNode root) {
        if ("turn.completed".equals(root.path("type").asText("")) && root.has("usage")) {
            return root.path("usage");
        }
        JsonNode event = root.path("event");
        if ("turn.completed".equals(event.path("type").asText("")) && event.has("usage")) {
            return event.path("usage");
        }
        return null;
    }

    private AgentTokenUsageParseResult resolveResultUsage(JsonNode root, String sourceName) {
        JsonNode directUsage = root.path("usage");
        if ("result".equals(root.path("type").asText(""))) {
            TokenUsage parsed = TokenUsageParserSupport.parseAcpUsage(directUsage);
            if (parsed.known()) {
                return new AgentTokenUsageParseResult(parsed, sourceName + ":result.usage", List.of());
            }
        }

        JsonNode resultUsage = root.path("result").path("usage");
        TokenUsage parsed = TokenUsageParserSupport.parseAcpUsage(resultUsage);
        if (parsed.known()) {
            return new AgentTokenUsageParseResult(parsed, sourceName + ":result.usage", List.of());
        }

        return null;
    }

    private JsonNode findLastTokenUsage(JsonNode root) {
        if ("token_count.info".equals(root.path("type").asText("")) && root.has("last_token_usage")) {
            return root.path("last_token_usage");
        }
        JsonNode tokenCount = root.path("token_count");
        if (tokenCount.has("last_token_usage")) {
            return tokenCount.path("last_token_usage");
        }
        return null;
    }
}
