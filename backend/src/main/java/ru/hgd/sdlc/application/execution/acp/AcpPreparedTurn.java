package ru.hgd.sdlc.application.execution.acp;

import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.util.Objects;
import java.util.function.Supplier;

/** A prepared session and exactly one opportunity to send the prompt. */
public final class AcpPreparedTurn implements AutoCloseable {
    private final String sessionId;
    private final AcpModelSelection modelSelection;
    private Supplier<AcpTurnResult> sendPrompt;
    private Runnable cleanup;
    private final Runnable discard;

    public AcpPreparedTurn(String sessionId, AcpModelSelection modelSelection, Supplier<AcpTurnResult> sendPrompt,
            Runnable cleanup) {
        this(sessionId, modelSelection, sendPrompt, cleanup, () -> {});
    }

    public AcpPreparedTurn(String sessionId, AcpModelSelection modelSelection, Supplier<AcpTurnResult> sendPrompt,
            Runnable cleanup, Runnable discard) {
        this.sessionId = Objects.requireNonNull(sessionId);
        this.modelSelection = modelSelection;
        this.sendPrompt = Objects.requireNonNull(sendPrompt);
        this.cleanup = Objects.requireNonNull(cleanup);
        this.discard = Objects.requireNonNull(discard);
    }

    public String sessionId() {
        return sessionId;
    }

    public AcpModelSelection modelSelection() {
        return modelSelection;
    }

    public synchronized AcpTurnResult prompt() {
        if (sendPrompt == null) {
            throw new AcpRuntimeException("ACP_PREPARED_TURN_CONSUMED", "ACP turn is closed or was already sent");
        }
        var send = sendPrompt;
        sendPrompt = null;
        return send.get();
    }

    @Override
    public synchronized void close() {
        boolean unsent = sendPrompt != null;
        sendPrompt = null;
        if (cleanup != null) {
            Runnable release = cleanup;
            cleanup = null;
            try {
                if (unsent) {
                    discard.run();
                }
            } finally {
                release.run();
            }
        }
    }
}
