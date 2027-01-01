package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;
import java.util.function.Consumer;

public interface GateConversationUseCase {
    GateAskResult askGate(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor);

    void streamGateAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
            Consumer<GateAskStreamEvent> eventConsumer);

    GatePromptPreview preview(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor);

    GateChatModelStateResult getGateChatModelState(UUID runId, UUID gateId, String authorization, User actor);
}
