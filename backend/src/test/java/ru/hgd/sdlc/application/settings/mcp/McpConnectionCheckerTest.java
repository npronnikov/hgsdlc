package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

class McpConnectionCheckerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void modernServerRespondsToStatelessPing() {
        StubExchange exchange = new StubExchange();
        exchange.respond(200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
        McpConnectionChecker checker = new McpConnectionChecker(exchange, objectMapper);

        McpConnectionCheckResult result = checker.check("https://mcp.example.com/mcp", Map.of());

        Assertions.assertEquals(McpConnectionCheckResult.Status.OK, result.status());
        Assertions.assertEquals(McpConnectionCheckResult.Mode.MODERN, result.mode());
        Assertions.assertEquals("2026-07-28", result.protocolVersion());
        Assertions.assertEquals(1, exchange.requests.size());
        Assertions.assertEquals("ping", exchange.requests.get(0).headers().get("Mcp-Method"));
        Assertions.assertTrue(exchange.requests.get(0).headers().get("Accept").contains("text/event-stream"));
    }

    @Test
    void modernServerWithUnsupportedVersionRetriesAdvertisedVersion() {
        StubExchange exchange = new StubExchange();
        exchange.respond(400, "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32600,"
                + "\"message\":\"unsupported\",\"data\":{\"supported\":[\"2025-11-25\"]}}}");
        exchange.respond(200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
        McpConnectionChecker checker = new McpConnectionChecker(exchange, objectMapper);

        McpConnectionCheckResult result = checker.check("https://mcp.example.com/mcp", Map.of());

        Assertions.assertEquals(McpConnectionCheckResult.Status.OK, result.status());
        Assertions.assertEquals(McpConnectionCheckResult.Mode.MODERN, result.mode());
        Assertions.assertEquals("2025-11-25", result.protocolVersion());
        Assertions.assertEquals("2025-11-25", exchange.requests.get(1).headers().get("MCP-Protocol-Version"));
    }

    @Test
    void legacyServerFallsBackToInitializeHandshake() {
        StubExchange exchange = new StubExchange();
        exchange.respond(400, ""); // modern probe не распознан
        exchange.respond(200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}");
        exchange.respond(202, "");
        exchange.respond(200, "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        McpConnectionChecker checker = new McpConnectionChecker(exchange, objectMapper);

        McpConnectionCheckResult result = checker.check("http://127.0.0.1:3333/mcp", Map.of());

        Assertions.assertEquals(McpConnectionCheckResult.Status.OK, result.status());
        Assertions.assertEquals(McpConnectionCheckResult.Mode.LEGACY, result.mode());
        Assertions.assertEquals("2025-06-18", result.protocolVersion());
        Assertions.assertEquals(4, exchange.requests.size());
        Assertions.assertTrue(exchange.requests.get(1).jsonBody().contains("initialize"));
        Assertions.assertTrue(exchange.requests.get(2).jsonBody().contains("notifications/initialized"));
        Assertions.assertTrue(exchange.requests.get(3).jsonBody().contains("tools/list"));
    }

    @Test
    void legacyServerForwardsSessionIdAfterInitialize() {
        StubExchange exchange = new StubExchange();
        exchange.respond(400, "");
        exchange.respond(200,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2024-11-05\"}}",
                Map.of("mcp-session-id", List.of("mcp-session-gitverse")));
        exchange.respond(202, "");
        exchange.respond(200, "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        McpConnectionChecker checker = new McpConnectionChecker(exchange, objectMapper);

        McpConnectionCheckResult result = checker.check(
                "https://mcp.gitverse.ru", Map.of("Authorization", "Bearer token"));

        Assertions.assertEquals(McpConnectionCheckResult.Status.OK, result.status());
        Assertions.assertEquals(McpConnectionCheckResult.Mode.LEGACY, result.mode());
        Assertions.assertEquals("2024-11-05", result.protocolVersion());
        Assertions.assertFalse(exchange.requests.get(1).headers().containsKey("Mcp-Session-Id"));
        Assertions.assertEquals("mcp-session-gitverse",
                exchange.requests.get(2).headers().get("Mcp-Session-Id"));
        Assertions.assertEquals("mcp-session-gitverse",
                exchange.requests.get(3).headers().get("Mcp-Session-Id"));
        Assertions.assertEquals("Bearer token", exchange.requests.get(3).headers().get("Authorization"));
    }

    @Test
    void nonMcpEndpointFailsHandshake() {
        StubExchange exchange = new StubExchange();
        exchange.respond(404, "<html>not found</html>");
        exchange.respond(404, "<html>not found</html>");
        McpConnectionChecker checker = new McpConnectionChecker(exchange, objectMapper);

        McpConnectionCheckResult result = checker.check("https://example.com/api", Map.of());

        Assertions.assertEquals(McpConnectionCheckResult.Status.FAILED, result.status());
        Assertions.assertEquals(McpConnectionCheckResult.ErrorCode.NOT_MCP, result.errorCode());
    }

    @Test
    void authErrorClassified() {
        StubExchange exchange = new StubExchange();
        exchange.respond(401, "");
        McpConnectionChecker checker = new McpConnectionChecker(exchange, objectMapper);

        McpConnectionCheckResult result = checker.check("https://mcp.example.com/mcp", Map.of());

        Assertions.assertEquals(McpConnectionCheckResult.Status.FAILED, result.status());
        Assertions.assertEquals(McpConnectionCheckResult.ErrorCode.AUTH, result.errorCode());
    }

    @Test
    void networkErrorClassified() {
        StubExchange exchange = new StubExchange();
        exchange.fail(new McpHttpExchangePort.McpNetworkException("connection refused", null));
        McpConnectionChecker checker = new McpConnectionChecker(exchange, objectMapper);

        McpConnectionCheckResult result = checker.check("https://mcp.example.com/mcp", Map.of());

        Assertions.assertEquals(McpConnectionCheckResult.Status.FAILED, result.status());
        Assertions.assertEquals(McpConnectionCheckResult.ErrorCode.NETWORK, result.errorCode());
        Assertions.assertTrue(result.isNetworkError());
    }

    @Test
    void legacyToolsListFailureIsHandshakeFailure() {
        StubExchange exchange = new StubExchange();
        exchange.respond(400, "");
        exchange.respond(200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}");
        exchange.respond(202, "");
        exchange.respond(500, "boom");
        McpConnectionChecker checker = new McpConnectionChecker(exchange, objectMapper);

        McpConnectionCheckResult result = checker.check("https://mcp.example.com/mcp", Map.of());

        Assertions.assertEquals(McpConnectionCheckResult.Status.FAILED, result.status());
        Assertions.assertEquals(McpConnectionCheckResult.ErrorCode.HANDSHAKE_FAILED, result.errorCode());
    }

    private static final class StubExchange implements McpHttpExchangePort {
        private final Deque<Object> outcomes = new ArrayDeque<>();
        private final List<McpHttpRequest> requests = new ArrayList<>();

        void respond(int status, String body) {
            respond(status, body, Map.of());
        }

        void respond(int status, String body, Map<String, List<String>> headers) {
            outcomes.add(new McpHttpResponse(status, "application/json", body, headers));
        }

        void fail(McpNetworkException ex) {
            outcomes.add(ex);
        }

        @Override
        public McpHttpResponse execute(McpHttpRequest request) {
            requests.add(new McpHttpRequest(request.url(), Map.copyOf(request.headers()), request.jsonBody()));
            Object outcome = outcomes.poll();
            if (outcome == null) {
                return new McpHttpResponse(500, "application/json", "no stub");
            }
            if (outcome instanceof McpNetworkException ex) {
                throw ex;
            }
            return (McpHttpResponse) outcome;
        }
    }
}
