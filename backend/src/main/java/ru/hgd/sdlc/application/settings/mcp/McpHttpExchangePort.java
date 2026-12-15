package ru.hgd.sdlc.application.settings.mcp;

import java.util.Map;

/**
 * Порт исходящего HTTP для MCP health-check. Реализация — в adapters
 * (application не зависит от java.net.http деталей транспорта).
 */
public interface McpHttpExchangePort {

    McpHttpResponse execute(McpHttpRequest request);

    record McpHttpRequest(String url, Map<String, String> headers, String jsonBody) {
    }

    record McpHttpResponse(int statusCode, String contentType, String body) {
    }

    /** Сетевая ошибка (timeout, DNS, обрыв соединения) — не путать с HTTP-ошибкой. */
    class McpNetworkException extends RuntimeException {
        public McpNetworkException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
