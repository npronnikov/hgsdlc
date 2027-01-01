package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;

import java.util.UUID;
import java.util.function.Consumer;

public interface RunOwnerGateConversation {
    GateAskResult ask(UUID runId, UUID gateId, GateAskCommand command, String authorization);

    void streamAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization,
            Consumer<GateAskStreamEvent> events);

    GatePromptPreview preview(UUID runId, UUID gateId, GateAskCommand command, String authorization);

    GateChatModelStateResult models(UUID runId, UUID gateId, String authorization);
}
