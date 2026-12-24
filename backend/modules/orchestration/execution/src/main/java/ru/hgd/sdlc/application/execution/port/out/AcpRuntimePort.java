package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.acp.AcpAttemptContext;
import ru.hgd.sdlc.application.execution.acp.AcpNodeContext;
import ru.hgd.sdlc.application.execution.acp.AcpRunLaunch;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.domain.execution.AiSessionMode;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public interface AcpRuntimePort {
    /**
     * Executes a standalone ACP turn, including its internal session retries.
     * A managed runtime confirms exit of all processes launched by the turn before
     * returning a result and propagates cleanup failures to the caller.
     */
    AcpTurnResult executeNodeTurn(NodeTurnRequest request);

    AcpPreparedTurn prepareNodeTurn(NodeTurnRequest request);

    default AcpTurnResult prompt(AcpPreparedTurn turn) {
        return turn.prompt();
    }

    AcpTurnResult executeAskTurn(AskTurnRequest request, AcpTurnListener listener);

    void cancelTurn(CancelTurnRequest request);

    AcpSessionModels loadSessionModels(SessionModelsRequest request);

    record NodeTurnRequest(
            AcpRunLaunch run,
            AcpNodeContext node,
            AcpAttemptContext execution,
            String codingAgent,
            Path runWorkspaceRoot,
            Path promptPath,
            Path stdoutPath,
            Path stderrPath,
            String requestedModel,
            AiSessionMode sessionMode,
            AcpSessionOperation sessionOperation,
            String sessionId,
            String resumeStrategy,
            String sessionLookup,
            @com.fasterxml.jackson.annotation.JsonIgnore List<AcpMcpServer> mcpServers,
            List<Path> readOnlyRoots,
            TurnContinuation clarificationTurn
    ) {
        public NodeTurnRequest {
            mcpServers = List.copyOf(mcpServers);
            readOnlyRoots = readOnlyRoots == null ? List.of() : List.copyOf(readOnlyRoots);
        }
    }

    record TurnContinuation(int turnNo, long deadlineNanos, String reply, Consumer<String> onSessionReady) {
        public boolean isReplyTurn() {
            return reply != null;
        }
    }

    record AskTurnRequest(
            AcpRunLaunch run,
            UUID gateId,
            String codingAgent,
            Path runWorkspaceRoot,
            String prompt,
            Path stdoutPath,
            Path stderrPath,
            String requestedModel,
            String sessionId
    ) {
    }

    record CancelTurnRequest(
            AcpRunLaunch run,
            UUID gateId,
            String codingAgent,
            Path runWorkspaceRoot,
            String sessionId
    ) {
    }

    record SessionModelsRequest(
            AcpRunLaunch run,
            UUID gateId,
            String codingAgent,
            Path runWorkspaceRoot,
            String sessionId
    ) {
    }
}
