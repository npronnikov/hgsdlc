package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;

import java.nio.file.Path;
import java.time.Instant;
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
                          List<String> skills, List<String> subagents, List<Path> readOnlyRoots) {}

    public AcpTurnResult execute(Request request) {
        RunEntity judgeRun = RunEntity.builder().id(request.contextId()).workspaceRoot(request.root().toString())
                .flowSnapshotJson("{}").modelResolutionJson("{}").launchSource(RunLaunchSource.BENCHMARK).build();
        NodeModel judgeNode = NodeModel.builder().id("final-judge").nodeKind("ai").type("ai")
                .model(request.model()).skillRefs(request.skills()).subagentRefs(request.subagents())
                .instruction(request.prompt()).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder().id(UUID.randomUUID())
                .runId(request.contextId()).nodeId("final-judge").nodeKind("ai").attemptNo(request.attempt())
                .startedAt(Instant.now()).build();
        return acp.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(judgeRun, judgeNode, execution,
                request.codingAgent(), request.root(), request.promptFile(), request.stdoutFile(), request.stderrFile(),
                request.model(), AiSessionMode.ISOLATED_ATTEMPT_SESSIONS, AcpSessionOperation.NEW_SESSION,
                null, null, null, List.of(), Map.of(), "", request.readOnlyRoots()));
    }
}
