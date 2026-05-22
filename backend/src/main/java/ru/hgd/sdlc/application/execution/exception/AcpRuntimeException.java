package ru.hgd.sdlc.application.execution.exception;

import java.util.Map;

public class AcpRuntimeException extends RuntimeException {
    private final String errorCode;
    private final Map<String, Object> details;

    public AcpRuntimeException(String errorCode, String message) {
        this(errorCode, message, Map.of());
    }

    public AcpRuntimeException(String errorCode, String message, Map<String, Object> details) {
        super(message);
        this.errorCode = errorCode;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public String getErrorCode() {
        return errorCode;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
