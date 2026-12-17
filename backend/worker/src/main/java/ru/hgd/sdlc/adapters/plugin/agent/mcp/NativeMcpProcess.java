package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** Sequential diagnostic RPCs. Never log wire data or include it in error responses. */
final class NativeMcpProcess implements AutoCloseable {
    private final ObjectMapper json;
    private final AgentMcpProbe.Request request;
    private final BufferedReader reader;
    private final OutputStream stdin;
    private int sequence;

    NativeMcpProcess(ObjectMapper json, AgentMcpProbe.Request request, Process process) {
        this.json = json;
        this.request = request;
        this.reader = stdout(process);
        this.stdin = process.getOutputStream();
    }

    static BufferedReader stdout(Process process) {
        return new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }

    JsonNode call(String method, Map<String, ?> params) throws IOException, TimeoutException {
        return call(method, params, ignored -> {});
    }

    JsonNode call(String method, Map<String, ?> params, Consumer<JsonNode> onUpdate) throws IOException, TimeoutException {
        request.remaining();
        var message = json.createObjectNode().put("jsonrpc", "2.0").put("id", ++sequence).put("method", method);
        message.set("params", json.valueToTree(params));
        write(message);
        while (true) {
            var response = readFrame();
            if (response.has("method")) {
                if (isSessionUpdate(response)) onUpdate.accept(response.path("params"));
                continue;
            }
            if (response.path("id").asInt(-1) != sequence) continue;
            if (response.hasNonNull("error")) throw new RpcError(response.at("/error/code").asInt());
            return response.path("result");
        }
    }

    JsonNode nextSessionUpdate() throws IOException, TimeoutException {
        while (true) {
            var frame = readFrame();
            if (isSessionUpdate(frame)) return frame.path("params");
        }
    }

    private boolean isSessionUpdate(JsonNode frame) {
        return !frame.has("id") && "session/update".equals(frame.path("method").textValue());
    }

    private JsonNode readFrame() throws IOException, TimeoutException {
        while (true) {
            request.remaining();
            try {
                var response = json.readTree(readLine());
                if (response != null && response.isObject()) return response;
            } catch (JsonProcessingException ignored) {
                // A Runtime wrapper can print a startup banner before the first ACP frame.
            }
        }
    }

    private void write(Object message) throws IOException {
        stdin.write(json.writeValueAsBytes(message));
        stdin.write('\n');
        stdin.flush();
    }

    private String readLine() throws IOException {
        var line = new StringBuilder();
        int next;
        while ((next = reader.read()) != -1 && next != '\n') {
            if (line.length() >= 4 * 1024 * 1024) throw new IOException("Agent response exceeded the size limit");
            line.append((char) next);
        }
        if (next == -1 && line.isEmpty()) throw new IOException("Agent exited before reporting MCP status");
        return line.toString();
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }

    static final class RpcError extends IOException {
        final int code;
        final McpDiagnosticResult result;

        RpcError(int code) {
            this.code = code;
            result = code == -32601 ? McpDiagnosticResult.unsupportedVersion() : McpDiagnosticResult.unconfirmed();
        }
    }
}
