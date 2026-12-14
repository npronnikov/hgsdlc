package ru.hgd.sdlc.application.execution.exception;

import java.util.Map;

public class AcpProcessLimitReachedException extends AcpRuntimeException {
    public static final String ERROR_CODE = "ACP_PROCESS_LIMIT_REACHED";

    public AcpProcessLimitReachedException(String message, Map<String, Object> details) {
        super(ERROR_CODE, message, details);
    }
}
