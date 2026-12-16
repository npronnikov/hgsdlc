package ru.hgd.sdlc.application.settings.mcp;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Порт исходящего HTTP для MCP health-check. Реализация — в adapters
 * (application не зависит от java.net.http деталей транспорта).
 */
public interface McpHttpExchangePort {

    McpHttpResponse execute(McpHttpRequest request);

    record McpHttpRequest(String url, Map<String, String> headers, String jsonBody) {
    }

    record McpHttpResponse(int statusCode, String contentType, String body, Map<String, List<String>> headers) {
        public McpHttpResponse(int statusCode, String contentType, String body) {
            this(statusCode, contentType, body, Map.of());
        }

        public Optional<String> firstHeader(String name) {
            if (headers == null) {
                return Optional.empty();
            }
            return headers.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                    .flatMap(entry -> entry.getValue().stream())
                    .findFirst();
        }
    }

    /** Сетевая ошибка (timeout, DNS, обрыв соединения) — не путать с HTTP-ошибкой. */
    class McpNetworkException extends RuntimeException {
        public McpNetworkException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
