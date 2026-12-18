package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseRequest;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParser;
import ru.hgd.sdlc.application.execution.usage.TokenUsageParserSupport;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@Service
public class TokenUsageCaptureService {
    private final List<AgentTokenUsageParser> parsers;
    private final AgentTokenUsageParser fallbackParser;
    private final TokenUsageTxService tokenUsageTxService;
    private final ObjectMapper objectMapper;

    public TokenUsageCaptureService(
            List<AgentTokenUsageParser> parsers,
            TokenUsageTxService tokenUsageTxService,
            ObjectMapper objectMapper
    ) {
        List<AgentTokenUsageParser> resolvedParsers = new ArrayList<>();
        AgentTokenUsageParser resolvedFallback = null;
        if (parsers != null) {
            for (AgentTokenUsageParser parser : parsers) {
                if (parser.getClass().getSimpleName().equals("FallbackTokenUsageParser")) {
                    resolvedFallback = parser;
                } else {
                    resolvedParsers.add(parser);
                }
            }
        }
        this.parsers = List.copyOf(resolvedParsers);
        this.fallbackParser = resolvedFallback;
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
        captureAfterAiTurn(run, execution, codingAgent, stdoutPath, stderrPath, exitCode, 1, 0, 0);
    }

    public void captureAfterAiTurn(
            RunEntity run, NodeExecutionEntity execution, String codingAgent,
            Path stdoutPath, Path stderrPath, Integer exitCode, int turnNo, long stdoutOffset, long stderrOffset
    ) {
        String normalizedAgent = TextUtil.normalize(codingAgent);
        try {
            AgentTokenUsageParseResult result = parseUsage(execution, normalizedAgent, stdoutPath, stderrPath,
                    exitCode, stdoutOffset, stderrOffset);
            if (turnNo == 1) {
                tokenUsageTxService.persistCapturedUsage(run.getId(), execution.getId(), normalizedAgent, result);
            } else {
                tokenUsageTxService.persistTurnUsage(run.getId(), execution.getId(), normalizedAgent, result, turnNo);
            }
        } catch (Exception ex) {
            try {
                tokenUsageTxService.persistCaptureFailure(run.getId(), execution.getId(), normalizedAgent, ex.getMessage());
            } catch (Exception ignored) {
            }
        }
    }

    public void captureOwnedAiTurn(
            RunWork work, NodeExecutionEntity execution, String codingAgent, Path stdoutPath, Path stderrPath,
            Integer exitCode, int turnNo, long stdoutOffset, long stderrOffset
    ) {
        String normalizedAgent = TextUtil.normalize(codingAgent);
        try {
            AgentTokenUsageParseResult result = parseUsage(execution, normalizedAgent, stdoutPath, stderrPath,
                    exitCode, stdoutOffset, stderrOffset);
            tokenUsageTxService.persistOwnedTurnUsage(work, normalizedAgent, result, turnNo);
        } catch (Exception ex) {
            try {
                tokenUsageTxService.persistOwnedCaptureFailure(work, normalizedAgent, ex.getMessage());
            } catch (Exception ignored) {
            }
        }
    }

    private AgentTokenUsageParseResult parseUsage(
            NodeExecutionEntity execution, String normalizedAgent, Path stdoutPath, Path stderrPath,
            Integer exitCode, long stdoutOffset, long stderrOffset
    ) {
        ReadLogResult stdout = readLog(stdoutPath, "stdout", stdoutOffset);
        ReadLogResult stderr = readLog(stderrPath, "stderr", stderrOffset);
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
        return new AgentTokenUsageParseResult(parsed.usage(), parsed.source(), warnings);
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
                    String usageScope = usageNode.path("details").path("cumulative").asBoolean() ? ":cumulative" : "";
                    lastKnown = new AgentTokenUsageParseResult(
                            usage, sourceName + ":acp.token_usage" + usageScope, List.of());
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
        for (AgentTokenUsageParser parser : parsers) {
            if (parser.supports(codingAgent)) {
                return parser;
            }
        }
        if (fallbackParser != null) {
            return fallbackParser;
        }
        throw new IllegalStateException("Fallback token usage parser is not configured");
    }

    private ReadLogResult readLog(Path path, String label, long offset) {
        if (path == null || !Files.exists(path)) {
            return new ReadLogResult("", List.of());
        }
        try (var stream = Files.newInputStream(path)) {
            stream.skipNBytes(offset);
            return new ReadLogResult(new String(stream.readAllBytes(), StandardCharsets.UTF_8), List.of());
        } catch (Exception ex) {
            return new ReadLogResult("", List.of(label + "_unreadable:" + ex.getMessage()));
        }
    }

    private record ReadLogResult(String content, List<String> warnings) {}
}
