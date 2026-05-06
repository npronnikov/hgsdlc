package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateChatMessageEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.UUID;

public interface ExecutionStartUseCase {
    RunEntity createRun(CreateRunCommand command, User user);

    void dispatchStartRun(UUID runId);

    RunEntity resumeRun(UUID runId);

    RunEntity retryRun(UUID runId, User user);

    RunEntity giveUpRun(UUID runId, User user);

    RunEntity retryPublish(UUID runId, User user);

    GateAskResult askGate(UUID gateId, String question, String selectedDiff);

    List<GateChatMessageEntity> getGateChatHistory(UUID gateId);
}
