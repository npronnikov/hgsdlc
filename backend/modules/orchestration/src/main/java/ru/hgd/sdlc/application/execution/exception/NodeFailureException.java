package ru.hgd.sdlc.application.execution.exception;

import ru.hgd.sdlc.domain.execution.AuditEvent;

import java.util.Map;

/** Failure from a node attempt with its audit event type. */
public class NodeFailureException extends RuntimeException {
    private final String errorCode;
    private final String auditEventType;
    private final Map<String, Object> details;

    public NodeFailureException(String errorCode, String message, boolean validationFailure) {
        this(errorCode, message, validationFailure, Map.of());
    }

    public NodeFailureException(String errorCode, String message, boolean validationFailure,
                                Map<String, Object> details) {
        this(errorCode, message,
                validationFailure ? AuditEvent.NODE_VALIDATION_FAILED : AuditEvent.NODE_EXECUTION_FAILED,
                details);
    }

    public NodeFailureException(String errorCode, String message, String auditEventType,
                                Map<String, Object> details) {
        super(message);
        this.errorCode = errorCode;
        this.auditEventType = auditEventType;
        this.details = details == null ? Map.of() : details;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getAuditEventType() {
        return auditEventType;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
