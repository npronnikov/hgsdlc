package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseRequest;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParser;
import ru.hgd.sdlc.application.execution.usage.TokenUsageParserSupport;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.EventFormat;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@Service
public class TokenUsageCaptureService {
    private final List<AgentTokenUsageParser> parsers;
    private final AgentTemplateLoader agents;
    private final TokenUsageTxService tokenUsageTxService;
    private final ObjectMapper objectMapper;

    public TokenUsageCaptureService(
            List<AgentTokenUsageParser> parsers,
            TokenUsageTxService tokenUsageTxService,
            ObjectMapper objectMapper,
            AgentTemplateLoader agents
    ) {
        this.agents = agents;
        this.parsers = parsers == null ? List.of() : List.copyOf(parsers);
        this.tokenUsageTxService = tokenUsageTxService;
        this.objectMapper = objectMapper;
    }

    public void captureAfterAiInvocation(
            RunEntity run,
            NodeExecutionEntity execution,
            String codingAgent,
            Path stdoutPath,
            Path stderrPath,
            Integer exitCode
    ) {
        String normalizedAgent = TextUtil.normalize(codingAgent);
        try {
            ReadLogResult stdout = readLog(stdoutPath, "stdout");
            ReadLogResult stderr = readLog(stderrPath, "stderr");
            AgentTokenUsageParseResult acpUsage = parseAcpNormalizedUsage(stdout.content(), stderr.content());
            AgentTokenUsageParseResult parsed;
            if (acpUsage.usage().known()) {
                parsed = acpUsage;
            } else {
                AgentTokenUsageParser parser = resolveParser(normalizedAgent);
                parsed = parser.parse(new AgentTokenUsageParseRequest(
                        normalizedAgent,
                        stdout.content(),
                        stderr.content(),
                        exitCode,
                        execution.getAgentSessionId()
                ));
            }
            List<String> warnings = new ArrayList<>();
            warnings.addAll(stdout.warnings());
            warnings.addAll(stderr.warnings());
            warnings.addAll(parsed.warnings());
            tokenUsageTxService.persistCapturedUsage(
                    run.getId(),
                    execution.getId(),
                    normalizedAgent,
                    new AgentTokenUsageParseResult(parsed.usage(), parsed.source(), warnings)
            );
        } catch (Exception ex) {
            try {
                tokenUsageTxService.persistCaptureFailure(run.getId(), execution.getId(), normalizedAgent, ex.getMessage());
            } catch (Exception ignored) {
            }
        }
    }

    private AgentTokenUsageParseResult parseAcpNormalizedUsage(String stdout, String stderr) {
        AgentTokenUsageParseResult stdoutResult = parseAcpNormalizedUsageStream(stdout, "stdout");
        if (stdoutResult.usage().known()) {
            return stdoutResult;
        }
        AgentTokenUsageParseResult stderrResult = parseAcpNormalizedUsageStream(stderr, "stderr");
        if (stderrResult.usage().known()) {
            return stderrResult;
        }
        return new AgentTokenUsageParseResult(TokenUsage.unknown(), "unavailable", List.of());
    }

    private AgentTokenUsageParseResult parseAcpNormalizedUsageStream(String raw, String sourceName) {
        if (raw == null || raw.isBlank()) {
            return new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
        }
        AgentTokenUsageParseResult lastKnown = new AgentTokenUsageParseResult(TokenUsage.unknown(), sourceName, List.of());
        for (String line : raw.split("\\R")) {
            String trimmed = line == null ? "" : line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(trimmed);
                JsonNode usageNode = findAcpNormalizedUsage(root);
                if (usageNode == null) {
                    continue;
                }
                TokenUsage usage = TokenUsageParserSupport.parseOpenAiUsage(usageNode);
                if (usage.known()) {
                    lastKnown = new AgentTokenUsageParseResult(usage, sourceName + ":acp.token_usage", List.of());
                }
            } catch (Exception ignored) {
            }
        }
        return lastKnown;
    }

    private JsonNode findAcpNormalizedUsage(JsonNode root) {
        if (root == null || root.isMissingNode() || root.isNull()) {
            return null;
        }
        String type = root.path("type").asText("");
        if (!"token_usage".equals(type) && !"turn_usage".equals(type)) {
            return null;
        }
        JsonNode data = root.path("data");
        if (data.has("usage")) {
            return data.path("usage");
        }
        if (root.has("usage")) {
            return root.path("usage");
        }
        return data.isMissingNode() ? null : data;
    }

    private AgentTokenUsageParser resolveParser(String codingAgent) {
        var format = agents.isSupported(codingAgent) ? agents.descriptor(codingAgent).getUsageFormat()
                : EventFormat.PLAIN;
        return parsers.stream().filter(parser -> parser.format() == format).findFirst()
                .orElseGet(() -> parsers.stream()
                        .filter(parser -> parser.format() == EventFormat.PLAIN)
                        .findFirst().orElseThrow(() -> new IllegalStateException("Fallback token usage parser is not configured")));
    }

    private ReadLogResult readLog(Path path, String label) {
        if (path == null || !Files.exists(path)) {
            return new ReadLogResult("", List.of());
        }
        try {
            return new ReadLogResult(Files.readString(path), List.of());
        } catch (Exception ex) {
            return new ReadLogResult("", List.of(label + "_unreadable:" + ex.getMessage()));
        }
    }

    private record ReadLogResult(String content, List<String> warnings) {}
}
