package ru.hgd.sdlc.application.execution.exception;

import java.util.Map;
import java.util.Set;

public final class AcpClientErrors {

    // Client-facing message derived ONLY from this map (never the raw exception — may carry secrets).
    // Keep an entry for EVERY thrown AcpRuntimeException code; AssistantStreamHandlerTest pins the union
    // against the source so a new code cannot silently fall through to the generic "Assistant error.".
    private static final Map<String, String> ERROR_MESSAGES = Map.ofEntries(
            Map.entry("ACP_ASSISTANT_FAILED", "Assistant failed to respond. Please try again."),
            Map.entry("ACP_ASSISTANT_BUSY", "Assistant is busy. Please retry shortly."),
            Map.entry("ACP_ASSISTANT_SESSION_UNAVAILABLE", "Could not restore the assistant session. No question was sent."),
            Map.entry("ACP_ASSISTANT_CHECKPOINT_FAILED", "Could not confirm the assistant session state. The question may have been processed."),
            Map.entry("ACP_TURN_ALREADY_ACTIVE", "A response is already being generated for this conversation."),
            Map.entry("ACP_SESSION_MISSING", "Assistant session expired. Please retry."),
            Map.entry("ACP_SESSION_MISMATCH", "The agent returned a different session than requested."),
            Map.entry("ACP_SESSION_RESUME_INTERRUPTED", "Assistant session resume was interrupted. Please retry."),
            Map.entry("ACP_ASK_SESSION_MISSING", "Assistant session is not available. Please retry."),
            Map.entry("ACP_TIMEOUT", "Assistant call timed out. Please retry."),
            Map.entry("ACP_CALL_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_CLIENT_GONE", "Assistant connection was lost."),
            Map.entry("RUN_CANCELLED", "The run was cancelled."),
            Map.entry("ACP_CALLBACK_WITHOUT_TURN", "Assistant call failed. Please retry."),
            Map.entry("ACP_FILE_READ_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_FILE_WRITE_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_IO_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_PATH_DENIED", "Assistant call failed. Please retry."),
            Map.entry("ACP_PROCESS_START_FAILED", "Assistant failed to start. Please retry."),
            Map.entry("AGENT_AUTH_REQUIRED", "The agent requires authentication. Check the agent credentials on the worker."),
            Map.entry("AGENT_PROFILE_INVALID", "Check the selected agent profile on the worker."),
            Map.entry("MCP_CONFIG_MATERIALIZATION_FAILED", "Could not prepare the MCP configuration for the agent."),
            Map.entry("ACP_SETTINGS_READ_FAILED", "Could not read the agent settings. Check the settings file."),
            Map.entry("ACP_PREPARED_PROCESS_REVOKED", "Assistant process changed. Please retry."),
            Map.entry("ACP_PREPARED_TURN_CONSUMED", "The prepared assistant request is no longer available. Please retry."),
            Map.entry("ACP_SECTION_CONFIGURATION_CHANGED", "Assistant configuration changed. Please retry."),
            Map.entry("ACP_COMPLETION_STOP_UNCONFIRMED", "Assistant process could not be stopped. Check the agent runtime before retrying."),
            Map.entry("ACP_COMPLETION_UNSUPPORTED", "This ACP bridge does not support verified task completion."),
            Map.entry("ACP_COMPLETION_OBSERVATION_LOST", "Agent activity could not be verified. Check the agent runtime."),
            Map.entry("ACP_COMPLETION_CHILD_FAILED", "A child task or its result processing failed."),
            Map.entry("ACP_COMPLETION_RESIDUAL_WORK", "The agent session still has unfinished work."),
            Map.entry("ACP_COMPLETION_UNKNOWN_SESSION", "The agent sent a callback from an unknown session."),
            Map.entry("ACP_COMPLETION_TIMEOUT", "Waiting for agent completion timed out."),
            Map.entry("ACP_COMPLETION_CANCELLED", "Waiting for agent completion was cancelled."),
            Map.entry("ACP_COMPLETION_STOPPED", "The agent did not finish successfully."),
            Map.entry("ACP_PROMPT_READ_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_WRITE_DENIED", "Assistant call failed. Please retry."),
            Map.entry("ACP_PROCESS_TERMINATED", "Assistant process ended unexpectedly. Please retry."),
            Map.entry("ACP_REQUEST_FAILED", "Assistant call failed. Please retry."),
            Map.entry("RUN_MODEL_UNAVAILABLE", "Selected coding agent model is no longer available."),
            Map.entry("ACP_PROCESS_LIMIT_REACHED", "Server is at capacity. Please retry shortly."),
            Map.entry("ACP_CAPACITY_UNAVAILABLE", "Server is at capacity. Please retry shortly.")
    );

    private AcpClientErrors() {}

    public static String errorCode(Throwable ex) {
        return ex instanceof AcpRuntimeException acp && acp.getErrorCode() != null
                ? acp.getErrorCode()
                : "acp_error";
    }

    /** Human-readable message derived ONLY from the whitelisted code. */
    public static String safeErrorMessage(Throwable ex) {
        return safeMessageForCode(errorCode(ex));
    }

    /** Safe message for a known code; the single source for client-facing text (never the raw cause). */
    public static String safeMessageForCode(String code) {
        return ERROR_MESSAGES.getOrDefault(code, "Assistant error.");
    }

    /** Every code that has a whitelisted client message. */
    public static Set<String> safeErrorCodes() {
        return ERROR_MESSAGES.keySet();
    }

    /**
     * Rewrap an arbitrary RuntimeException as a sanitized AcpRuntimeException for client responses.
     * The message comes from the error code. Preserve the original cause for server-side logs.
     */
    public static AcpRuntimeException rewrapForClient(RuntimeException ex) {
        Map<String, Object> details = ex instanceof AcpRuntimeException acp ? acp.getDetails() : Map.of();
        AcpRuntimeException safe = new AcpRuntimeException(errorCode(ex), safeErrorMessage(ex), details);
        safe.initCause(ex);
        return safe;
    }
}
