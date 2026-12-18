package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.acp.AcpAttemptContext;
import ru.hgd.sdlc.application.execution.acp.AcpNodeContext;
import ru.hgd.sdlc.application.execution.acp.AcpRunLaunch;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Creates the transient execution context for the Worker's isolated Final Judge ACP turn. */
public class BenchmarkJudgeAcpTurn {
    private final AcpRuntimePort acp;

    public BenchmarkJudgeAcpTurn(AcpRuntimePort acp) {
        this.acp = acp;
    }

    public record Request(UUID contextId, int attempt, String codingAgent, String model, String prompt,
                          Path root, Path promptFile, Path stdoutFile, Path stderrFile,
                          List<Path> readOnlyRoots) {}

    public AcpTurnResult execute(Request request) {
        var judgeRun = new AcpRunLaunch(request.contextId(), request.root().toString(), RunLaunchSource.BENCHMARK, true);
        var judgeNode = new AcpNodeContext("final-judge", request.prompt());
        var execution = new AcpAttemptContext(UUID.randomUUID(), "final-judge", request.attempt());
        return acp.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(judgeRun, judgeNode, execution,
                request.codingAgent(), request.root(), request.promptFile(), request.stdoutFile(), request.stderrFile(),
                request.model(), AiSessionMode.ISOLATED_ATTEMPT_SESSIONS, AcpSessionOperation.NEW_SESSION,
                null, null, null, List.of(), Map.of(), "", request.readOnlyRoots()));
    }
}
