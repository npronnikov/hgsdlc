package ru.hgd.sdlc.application.execution.exception;

public final class AcpModelProbeException extends RuntimeException {
    public enum Reason { ACP_START_FAILED, ACP_INITIALIZE_FAILED, ACP_SESSION_FAILED, ACP_TIMEOUT, NO_MODELS }

    private final Reason reason;

    public AcpModelProbeException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
