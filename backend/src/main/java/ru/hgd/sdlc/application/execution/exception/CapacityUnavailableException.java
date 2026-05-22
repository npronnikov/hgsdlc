package ru.hgd.sdlc.application.execution.exception;

import java.util.Map;

public class CapacityUnavailableException extends AcpRuntimeException {
    public static final String ERROR_CODE = "ACP_CAPACITY_UNAVAILABLE";

    public CapacityUnavailableException(String message, Map<String, Object> details) {
        super(ERROR_CODE, message, details);
    }
}
