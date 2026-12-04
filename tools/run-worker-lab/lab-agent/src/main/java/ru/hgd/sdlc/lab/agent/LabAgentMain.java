package ru.hgd.sdlc.lab.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class LabAgentMain {
    private final ObjectMapper json = new ObjectMapper();
    private final Path history;
    private final boolean command;
    private final Set<UUID> sessions = new java.util.HashSet<>();

    private LabAgentMain(boolean command) {
        this.command = command;
        this.history = Path.of(System.getenv("LAB_AGENT_HISTORY"));
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[1].startsWith("--launch-id=")
                || !Set.of("--acp", "--command").contains(args[0])) {
            throw new IllegalArgumentException("Expected lab process mode and launch id");
        }
        new LabAgentMain(args[0].equals("--command")).serve();
    }

    private void serve() throws Exception {
        Files.createDirectories(history);
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = input.readLine()) != null;) {
                JsonNode request = json.readTree(line);
                JsonNode id = request.path("id");
                try {
                    Object result = dispatch(request.path("method").asText(), request.path("params"));
                    if (!id.isMissingNode()) emit(Map.of("jsonrpc", "2.0", "id", id, "result", result));
                } catch (Exception failure) {
                    if (!id.isMissingNode()) emit(Map.of("jsonrpc", "2.0", "id", id,
                            "error", Map.of("code", -32603, "message", failure.toString())));
                }
            }
        }
    }

    private Object dispatch(String method, JsonNode parameters) throws Exception {
        if (command) {
            if (!method.equals("command/run")) throw new IllegalArgumentException("Expected command/run");
            byte[] input = Files.readAllBytes(Path.of("requirements.md"));
            String result = Files.readString(Path.of("app/src/result.txt"));
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
            if (!result.startsWith("requirements-sha256=" + digest + "\n")) return Map.of("exitCode", 2);
            Files.writeString(Path.of("app/report.json"), json.writeValueAsString(Map.of("inputSha256", digest, "ok", true)));
            return Map.of("exitCode", 0);
        }
        return switch (method) {
            case "initialize" -> Map.of("protocolVersion", 1, "agentCapabilities", Map.of("loadSession", true));
            case "session/new" -> newSession();
            case "session/load" -> load(UUID.fromString(parameters.path("sessionId").asText()));
            case "session/prompt" -> prompt(parameters);
            case "session/cancel" -> Map.of();
            default -> throw new IllegalArgumentException("Method unavailable: " + method);
        };
    }

    private Map<String, UUID> newSession() throws Exception {
        UUID id = UUID.randomUUID();
        Files.createFile(history.resolve(id + ".jsonl"));
        sessions.add(id);
        journal(id, "new", "");
        return Map.of("sessionId", id);
    }

    private Map<String, UUID> load(UUID id) throws Exception {
        if (Files.size(history.resolve(id + ".jsonl")) == 0) throw new IllegalStateException("Empty session");
        sessions.add(id);
        journal(id, "load", "");
        return Map.of("sessionId", id);
    }

    private Object prompt(JsonNode parameters) throws Exception {
        UUID id = UUID.fromString(parameters.path("sessionId").asText());
        if (!sessions.contains(id)) throw new IllegalStateException("Session not open");
        JsonNode work = json.readTree(parameters.path("prompt").path(0).path("text").asText());
        String position = work.path("position").asText();
        String context = work.path("context").asText("");
        journal(id, "prompt", position);
        if (position.equals("AI1")) {
            String feature = Files.readString(Path.of("feature.txt"));
            Files.writeString(Path.of("app/draft.md"), feature + (context.isEmpty() ? "" : "\n" + context));
            if (context.isEmpty()) {
                String question = "Какое поведение нужно проверить?";
                journal(id, "question", "q1");
                var output = Map.of("kind", "needs_clarification", "questionKey", "q1", "questionText", question);
                emit(Map.of("jsonrpc", "2.0", "method", "session/update", "params", Map.of("sessionId", id,
                        "update", Map.of("sessionUpdate", "agent_message_chunk",
                                "content", Map.of("type", "text", "text", json.writeValueAsString(output))))));
                return Map.of("stopReason", "end_turn");
            }
        } else if (position.equals("AI_FOLLOWUP")) {
            String draft = Files.readString(Path.of("app/draft.md"));
            Files.writeString(Path.of("app/validated-draft.md"), draft.strip() + "\n");
        } else if (position.equals("AI2")) {
            byte[] input = Files.readAllBytes(Path.of("requirements.md"));
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
            Files.createDirectories(Path.of("app/src"));
            Files.writeString(Path.of("app/src/result.txt"), "requirements-sha256=" + digest + "\n"
                    + new String(input, StandardCharsets.UTF_8) + (context.isEmpty() ? "" : "\n" + context));
            Files.writeString(Path.of("lib/test-result.txt"), digest);
        } else {
            throw new IllegalArgumentException("Unknown position");
        }
        journal(id, "completed", position);
        return Map.of("stopReason", "end_turn");
    }

    private void journal(UUID id, String event, String detail) throws Exception {
        Files.writeString(history.resolve(id + ".jsonl"), json.writeValueAsString(Map.of(
                "event", event, "detail", detail, "pid", ProcessHandle.current().pid())) + "\n", StandardOpenOption.APPEND);
    }

    private void emit(Object message) throws Exception {
        System.out.println(json.writeValueAsString(message));
        System.out.flush();
    }
}
