package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;
import java.util.function.Consumer;

public interface GateConversationActions {
    GateAskResult askGate(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor);

    void streamGateAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
            Consumer<GateAskStreamEvent> events);

    GateChatModelStateResult getGateChatModelState(UUID runId, UUID gateId, String sessionId, String authorization);
}
