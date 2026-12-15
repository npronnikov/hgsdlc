package ru.hgd.sdlc.application.settings.mcp;

import java.util.List;
import java.util.Map;

/**
 * Результат проверки подключения к удалённому MCP-серверу.
 * mode: MODERN (draft 2026-07-28, stateless) или LEGACY (2025-xx, initialize-handshake).
 */
public record McpConnectionCheckResult(
        Status status,
        Mode mode,
        String protocolVersion,
        ErrorCode errorCode,
        String message
) {
    public enum Status { OK, FAILED }

    public enum Mode { MODERN, LEGACY }

    public enum ErrorCode { NONE, AUTH, NETWORK, NOT_MCP, HANDSHAKE_FAILED }

    public static McpConnectionCheckResult ok(Mode mode, String protocolVersion) {
        return new McpConnectionCheckResult(Status.OK, mode, protocolVersion, ErrorCode.NONE, null);
    }

    public static McpConnectionCheckResult failed(ErrorCode errorCode, String message) {
        return new McpConnectionCheckResult(Status.FAILED, null, null, errorCode, message);
    }

    public boolean isNetworkError() {
        return status == Status.FAILED && errorCode == ErrorCode.NETWORK;
    }
}
