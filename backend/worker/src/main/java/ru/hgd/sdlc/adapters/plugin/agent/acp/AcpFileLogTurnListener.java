package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.TokenUsagePayload;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public class AcpFileLogTurnListener implements AcpTurnListener, AutoCloseable {
    private final AcpTurnPolicy turnPolicy;
    private final ObjectMapper objectMapper;
    private final BufferedWriter writer;

    public AcpFileLogTurnListener(AcpTurnPolicy turnPolicy, Path logPath, ObjectMapper objectMapper) {
        this(turnPolicy, logPath, objectMapper, false);
    }

    public AcpFileLogTurnListener(AcpTurnPolicy turnPolicy, Path logPath, ObjectMapper objectMapper, boolean append) {
        this.turnPolicy = turnPolicy;
        this.objectMapper = objectMapper;
        try {
            if (logPath.getParent() != null) {
                Files.createDirectories(logPath.getParent());
            }
            this.writer = append
                    ? Files.newBufferedWriter(logPath, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND,
                            LinkOption.NOFOLLOW_LINKS)
                    : Files.newBufferedWriter(logPath, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to open ACP log file: " + logPath, ex);
        }
    }

    @Override
    public AcpTurnPolicy turnPolicy() {
        return turnPolicy;
    }

    @Override
    public void onThought(String chunk) {
        write("agent_thought_chunk", chunk);
    }

    @Override
    public void onMessage(String chunk) {
        write("agent_message_chunk", chunk);
    }

    @Override
    public void onUsage(TokenUsage usage, String source) {
        ObjectNode data = objectMapper.createObjectNode();
        data.put("source", source == null ? "acp:session/update.usage" : source);
        data.set("usage", objectMapper.valueToTree(TokenUsagePayload.from(usage)));
        write("token_usage", data);
    }

    @Override
    public void onToolCall(String toolCallId, String title, String kind, String status) {
        ObjectNode data = objectMapper.createObjectNode();
        data.put("tool_call_id", toolCallId);
        data.put("title", title);
        data.put("kind", kind);
        data.put("status", status);
        write("tool_call", data);
    }

    @Override
    public void onToolCallUpdate(String toolCallId, String status) {
        ObjectNode data = objectMapper.createObjectNode();
        data.put("tool_call_id", toolCallId);
        data.put("status", status);
        write("tool_call_update", data);
    }

    public void done(String stopReason) {
        write("done", stopReason);
    }

    public void error(String message) {
        write("error", message);
    }

    private synchronized void write(String type, Object data) {
        try {
            ObjectNode node = objectMapper.createObjectNode();
            node.put("type", type);
            node.set("data", objectMapper.valueToTree(data));
            writer.write(objectMapper.writeValueAsString(node));
            writer.write('\n');
            writer.flush();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to write ACP log line", ex);
        }
    }

    @Override
    public void close() {
        try {
            writer.close();
        } catch (IOException ignored) {
        }
    }
}
