package ru.hgd.sdlc.application.execution.exception;

import java.util.Map;

/** A public Gate conversation error returned by the assigned worker. */
public class GateWorkerCallException extends RuntimeException {
    private final int status;
    private final String code;
    private final Map<String, Object> details;
    private final String retryAfter;

    public GateWorkerCallException(int status, String code, String message, Map<String, Object> details, String retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
        this.retryAfter = retryAfter;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> details() {
        return details;
    }

    public String retryAfter() {
        return retryAfter;
    }
}
