package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;

import java.util.UUID;

/** ACP sessions for Gate conversations, separate from the Run's processes and checkpoints. */
public interface GateConversationAcp {
    String mask(String prompt);

    String prompt(UUID conversationId, String prompt, String model, AcpTurnListener listener);

    /** Uses the shared catalog when no conversation or live session exists. */
    AcpSessionModels models(UUID conversationId);

    void cancel(UUID conversationId);
}
