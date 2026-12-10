package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public interface ExecutionStartUseCase {
    RunEntity createRun(CreateRunCommand command, User user);

    ru.hgd.sdlc.application.execution.service.PreparedRunCreation prepareRun(CreateRunCommand command, User user);

    boolean canAcceptStart();

    void dispatchStartRun(UUID runId);

    RunEntity resumeRun(UUID runId);

    RunEntity resumeRun(UUID runId, User user, String authorization);

    void validateOwnedResume(RunWork work, User user);

    RunEntity retryRun(UUID runId, User user);

    RunEntity retryRunAndDispatch(UUID runId, User user, String authorization);

    RunEntity retryOwnedRun(RunWork work, User user);

    RunEntity retryPublish(UUID runId, User user);

    RunEntity retryPublish(UUID runId, User user, String authorization);

    RunEntity retryOwnedPublish(RunWork work, User user);

    CaptureFailureSnapshotOutcome captureFailureSnapshot(UUID runId, String requestKey, User user, String authorization);

    FailureSnapshotResult retryFailureSnapshotPush(UUID runId, UUID operationId, User user, String authorization);

    GateAskResult askGate(UUID gateId, String question, String selectedDiff);

    GateAskResult askGate(UUID gateId, String question, String selectedDiff, String model);

    GateAskResult askGate(UUID gateId, String question, String selectedDiff, String model, String sessionId);

    GateAskResult askGate(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor);

    void streamGateAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
            Consumer<GateAskStreamEvent> eventConsumer);

    void streamGateAsk(
            UUID gateId,
            String question,
            String selectedDiff,
            String model,
            Consumer<GateAskStreamEvent> eventConsumer
    );

    void streamGateAsk(
            UUID gateId,
            String question,
            String selectedDiff,
            String model,
            String sessionId,
            Consumer<GateAskStreamEvent> eventConsumer
    );

    List<GateChatMessageView> getGateChatHistory(UUID gateId);

    GateChatModelStateResult getGateChatModelState(UUID gateId);

    GateChatModelStateResult getGateChatModelState(UUID gateId, String sessionId);

    GateChatModelStateResult getGateChatModelState(UUID runId, UUID gateId, String sessionId, String authorization);
}
