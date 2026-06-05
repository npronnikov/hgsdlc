package ru.hgd.sdlc.application.execution;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseRequest;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParser;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@Service
public class TokenUsageCaptureService {
    private final List<AgentTokenUsageParser> parsers;
    private final AgentTokenUsageParser fallbackParser;
    private final TokenUsageTxService tokenUsageTxService;

    public TokenUsageCaptureService(
            List<AgentTokenUsageParser> parsers,
            TokenUsageTxService tokenUsageTxService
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
            AgentTokenUsageParser parser = resolveParser(normalizedAgent);
            AgentTokenUsageParseResult parsed = parser.parse(new AgentTokenUsageParseRequest(
                    normalizedAgent,
                    stdout.content(),
                    stderr.content(),
                    exitCode,
                    execution.getAgentSessionId()
            ));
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
