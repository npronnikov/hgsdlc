package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Двухрежимный health-check удалённого MCP-сервера по Streamable HTTP.
 * 1. MODERN (draft 2026-07-28): stateless POST с заголовками MCP-Protocol-Version,
 *    Mcp-Method; recognized modern JSON-RPC error → retry с advertised версией.
 * 2. LEGACY (2025-xx): initialize → notifications/initialized → tools/list.
 * Классификация ошибок: 401/403 → AUTH, сеть → NETWORK, невалидный JSON-RPC → NOT_MCP.
 */
@Service
public class McpConnectionChecker {

    static final String MODERN_PROTOCOL_VERSION = "2026-07-28";
    static final String LEGACY_PROTOCOL_VERSION = "2025-06-18";
    static final String ACCEPT = "application/json, text/event-stream";

    private final McpHttpExchangePort exchange;
    private final ObjectMapper objectMapper;

    public McpConnectionChecker(McpHttpExchangePort exchange, ObjectMapper objectMapper) {
        this.exchange = exchange;
        this.objectMapper = objectMapper;
    }

    public McpConnectionCheckResult check(String url, Map<String, String> extraHeaders) {
        try {
            return doCheck(url, extraHeaders == null ? Map.of() : extraHeaders);
        } catch (McpHttpExchangePort.McpNetworkException ex) {
            return McpConnectionCheckResult.failed(McpConnectionCheckResult.ErrorCode.NETWORK, ex.getMessage());
        } catch (AuthException ex) {
            return McpConnectionCheckResult.failed(McpConnectionCheckResult.ErrorCode.AUTH, ex.getMessage());
        }
    }

    private McpConnectionCheckResult doCheck(String url, Map<String, String> extraHeaders) {
        McpConnectionCheckResult modern = tryModern(url, extraHeaders);
        if (modern != null) {
            return modern;
        }
        return tryLegacy(url, extraHeaders);
    }

    /** @return null, если сервер не распознан как modern — пробуем legacy. */
    private McpConnectionCheckResult tryModern(String url, Map<String, String> extraHeaders) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", "ping");
        ObjectNode meta = body.putObject("params").putObject("_meta");
        meta.put("io.modelcontextprotocol/protocolVersion", MODERN_PROTOCOL_VERSION);

        Map<String, String> headers = new LinkedHashMap<>(extraHeaders);
        headers.put("Accept", ACCEPT);
        headers.put("Content-Type", "application/json");
        headers.put("MCP-Protocol-Version", MODERN_PROTOCOL_VERSION);
        headers.put("Mcp-Method", "ping");

        McpHttpExchangePort.McpHttpResponse response = post(url, headers, body.toString());
        if (response.statusCode() == 200 && isJsonRpc(response.body())) {
            return McpConnectionCheckResult.ok(McpConnectionCheckResult.Mode.MODERN, MODERN_PROTOCOL_VERSION);
        }
        if (response.statusCode() == 400) {
            String supported = supportedVersionFromModernError(response.body());
            if (supported != null) {
                headers.put("MCP-Protocol-Version", supported);
                meta.put("io.modelcontextprotocol/protocolVersion", supported);
                McpHttpExchangePort.McpHttpResponse retry = post(url, headers, body.toString());
                if (retry.statusCode() == 200 && isJsonRpc(retry.body())) {
                    return McpConnectionCheckResult.ok(McpConnectionCheckResult.Mode.MODERN, supported);
                }
                return null;
            }
            // 400 без распознанной modern-ошибки — возможно legacy-сервер.
            return null;
        }
        if (response.statusCode() == 404 || response.statusCode() == 405) {
            return null;
        }
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new AuthException("MCP endpoint rejected credentials: HTTP " + response.statusCode());
        }
        return null;
    }

    private McpConnectionCheckResult tryLegacy(String url, Map<String, String> extraHeaders) {
        ObjectNode init = objectMapper.createObjectNode();
        init.put("jsonrpc", "2.0");
        init.put("id", 1);
        init.put("method", "initialize");
        ObjectNode params = init.putObject("params");
        params.put("protocolVersion", LEGACY_PROTOCOL_VERSION);
        params.putObject("capabilities");
        ObjectNode clientInfo = params.putObject("clientInfo");
        clientInfo.put("name", "hgsdlc-health-check");
        clientInfo.put("version", "1.0.0");

        Map<String, String> headers = new LinkedHashMap<>(extraHeaders);
        headers.put("Accept", ACCEPT);
        headers.put("Content-Type", "application/json");

        McpHttpExchangePort.McpHttpResponse response = post(url, headers, init.toString());
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new AuthException("MCP endpoint rejected credentials: HTTP " + response.statusCode());
        }
        if (response.statusCode() != 200) {
            return McpConnectionCheckResult.failed(
                    McpConnectionCheckResult.ErrorCode.NOT_MCP,
                    "Endpoint did not accept MCP initialize: HTTP " + response.statusCode());
        }
        JsonNode initResult = parse(response.body());
        String negotiated = initResult == null ? null : initResult.path("result").path("protocolVersion").asText(null);
        if (negotiated == null) {
            return McpConnectionCheckResult.failed(
                    McpConnectionCheckResult.ErrorCode.NOT_MCP,
                    "Response to initialize is not a valid MCP handshake");
        }
        response.firstHeader("Mcp-Session-Id")
                .filter(sessionId -> !sessionId.isBlank())
                .ifPresent(sessionId -> headers.put("Mcp-Session-Id", sessionId));

        ObjectNode initialized = objectMapper.createObjectNode();
        initialized.put("jsonrpc", "2.0");
        initialized.put("method", "notifications/initialized");
        McpHttpExchangePort.McpHttpResponse ack = post(url, headers, initialized.toString());
        if (ack.statusCode() != 200 && ack.statusCode() != 202) {
            return McpConnectionCheckResult.failed(
                    McpConnectionCheckResult.ErrorCode.HANDSHAKE_FAILED,
                    "notifications/initialized rejected: HTTP " + ack.statusCode());
        }

        ObjectNode list = objectMapper.createObjectNode();
        list.put("jsonrpc", "2.0");
        list.put("id", 2);
        list.put("method", "tools/list");
        McpHttpExchangePort.McpHttpResponse tools = post(url, headers, list.toString());
        if (tools.statusCode() == 200 && isJsonRpc(tools.body())) {
            return McpConnectionCheckResult.ok(McpConnectionCheckResult.Mode.LEGACY, negotiated);
        }
        return McpConnectionCheckResult.failed(
                McpConnectionCheckResult.ErrorCode.HANDSHAKE_FAILED,
                "tools/list failed after initialize: HTTP " + tools.statusCode());
    }

    private McpHttpExchangePort.McpHttpResponse post(String url, Map<String, String> headers, String body) {
        return exchange.execute(new McpHttpExchangePort.McpHttpRequest(url, headers, body));
    }

    private boolean isJsonRpc(String body) {
        JsonNode node = parse(body);
        return node != null && "2.0".equals(node.path("jsonrpc").asText())
                && (node.has("result") || node.has("error"));
    }

    /** Извлекает первую advertised версию из UnsupportedProtocolVersionError modern-ответа. */
    private String supportedVersionFromModernError(String body) {
        JsonNode node = parse(body);
        if (node == null) {
            return null;
        }
        JsonNode error = node.path("error");
        if (error.isMissingNode()) {
            return null;
        }
        JsonNode supported = error.path("data").path("supported");
        if (supported.isArray() && !supported.isEmpty()) {
            return supported.get(0).asText(null);
        }
        JsonNode supportedAlt = error.path("supported");
        if (supportedAlt.isArray() && !supportedAlt.isEmpty()) {
            return supportedAlt.get(0).asText(null);
        }
        return null;
    }

    private JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(body);
        } catch (Exception ex) {
            return null;
        }
    }

    private static final class AuthException extends RuntimeException {
        AuthException(String message) {
            super(message);
        }
    }
}
