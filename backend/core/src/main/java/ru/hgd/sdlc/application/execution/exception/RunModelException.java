package ru.hgd.sdlc.application.execution.exception;

public class RunModelException extends RuntimeException {
    private final String errorCode;

    private RunModelException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public static RunModelException catalogUnavailable() {
        return new RunModelException(
                "CODING_AGENT_MODEL_CATALOG_UNAVAILABLE",
                "Coding agent model catalog is unavailable"
        );
    }

    public static RunModelException catalogEmpty() {
        return new RunModelException(
                "CODING_AGENT_MODEL_CATALOG_EMPTY",
                "Coding agent returned no available models"
        );
    }

    public static RunModelException modelUnavailable(String modelId) {
        return new RunModelException(
                "RUN_MODEL_UNAVAILABLE",
                "Requested run model is unavailable: " + modelId
        );
    }

    public static RunModelException confirmationStale() {
        return new RunModelException(
                "RUN_MODEL_CONFIRMATION_STALE",
                "Confirmed model replacements no longer match the current coding agent catalog"
        );
    }

    public String getErrorCode() {
        return errorCode;
    }
}
