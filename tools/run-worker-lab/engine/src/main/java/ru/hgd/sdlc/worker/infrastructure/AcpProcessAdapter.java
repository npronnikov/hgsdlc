package ru.hgd.sdlc.worker.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.port.out.AcpProcessPort;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Position;

@Component
public class AcpProcessAdapter implements AcpProcessPort {
    private final Path executable;
    private final LabVolumeAdapter volume;
    private final ObjectMapper json;

    public AcpProcessAdapter(@Value("${lab.agent}") String executable, LabVolumeAdapter volume, ObjectMapper json) {
        this.executable = Path.of(executable).toAbsolutePath().normalize();
        this.volume = volume;
        this.json = json;
    }

    @Override
    public TurnProcess start(LabRunEntity run, UUID tick, Path workspace, boolean command) throws IOException {
        Path marker = Files.createDirectories(volume.processes().resolve(tick.toString()));
        String token = "--launch-id=" + tick;
        Files.writeString(marker.resolve("intent"), run.id() + "\n" + run.workerId() + "\n" + run.assignmentVersion());
        ProcessBuilder builder = new ProcessBuilder(executable.toString(), command ? "--command" : "--acp", token)
                .directory(workspace.toFile()).redirectError(marker.resolve("stderr.log").toFile());
        String javaHome = System.getProperty("java.home");
        builder.environment().clear();
        builder.environment().put("JAVA_HOME", javaHome);
        builder.environment().put("PATH", "/usr/bin:/bin");
        builder.environment().put("LAB_AGENT_HISTORY", volume.root().resolve("agent-home").resolve(run.id().toString())
                .resolve(Long.toString(run.assignmentVersion())).toString());
        Process process = builder.start();
        TurnProcess turn = new TurnProcess(process, workspace);
        try {
            Files.writeString(marker.resolve("process"), process.pid() + "\n"
                    + process.info().startInstant().orElseThrow(() -> new IOException("Process start time unavailable")));
            return turn;
        } catch (IOException | RuntimeException failure) {
            turn.close();
            throw failure;
        }
    }

    @Override
    public void recover() throws IOException {
        Files.createDirectories(volume.processes());
        try (var launches = Files.list(volume.processes())) {
            for (Path launch : launches.filter(Files::isDirectory).toList()) {
                String token = "--launch-id=" + UUID.fromString(launch.getFileName().toString());
                Path record = launch.resolve("process");
                if (Files.isRegularFile(record)) {
                    List<String> identity = Files.readAllLines(record);
                    if (identity.size() == 2) {
                        long pid = Long.parseLong(identity.getFirst());
                        Instant born = Instant.parse(identity.get(1));
                        var live = ProcessHandle.of(pid).filter(ProcessHandle::isAlive)
                                .filter(handle -> handle.info().startInstant().map(born::equals).orElse(false));
                        if (live.isPresent() && !tagged(live.get(), token)) {
                            throw new IOException("Cannot verify ownership of live process " + pid);
                        }
                    }
                }
                // Covers the window before the parent writes the PID. A fixture cannot write
                // workspace data before it receives a prompt on the old parent's stdin pipe.
                try (var all = ProcessHandle.allProcesses()) {
                    all.filter(ProcessHandle::isAlive).filter(handle -> tagged(handle, token))
                            .toList().forEach(AcpProcessAdapter::terminate);
                }
            }
        }
    }

    private static boolean tagged(ProcessHandle handle, String token) {
        return handle.info().arguments().stream().anyMatch(arguments -> List.of(arguments).contains(token));
    }

    private static void terminate(ProcessHandle handle) {
        handle.destroy();
        boolean interrupted = Thread.interrupted();
        try {
            while (handle.isAlive()) {
                try {
                    handle.onExit().get(750, TimeUnit.MILLISECONDS);
                } catch (TimeoutException waiting) {
                    handle.destroyForcibly();
                } catch (InterruptedException stopped) {
                    interrupted = true;
                    handle.destroyForcibly();
                } catch (ExecutionException failure) {
                    if (handle.isAlive()) throw new IllegalStateException("Cannot confirm child exit", failure);
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    public final class TurnProcess implements AcpProcessPort.TurnProcess {
        private final Process process;
        private final Path workspace;
        private final BufferedReader reader;
        private final BufferedWriter writer;
        private boolean canLoadSession;
        private int sequence;
        private JsonNode lastMessage;

        private TurnProcess(Process process, Path workspace) {
            this.process = process;
            this.workspace = workspace;
            reader = process.inputReader(StandardCharsets.UTF_8);
            writer = process.outputWriter(StandardCharsets.UTF_8);
        }

        @Override
        public void initialize() throws IOException, InterruptedException {
            JsonNode initialized = call("initialize", Map.of("protocolVersion", 1, "clientCapabilities", Map.of()));
            canLoadSession = initialized.path("agentCapabilities").path("loadSession").asBoolean();
        }

        @Override
        public UUID createSession() throws IOException, InterruptedException {
            return UUID.fromString(call("session/new", Map.of("cwd", workspace.toString(), "mcpServers", List.of()))
                    .path("sessionId").asText());
        }

        @Override
        public void loadSession(UUID session) throws IOException, InterruptedException {
            if (!canLoadSession) throw new IOException("Agent cannot reload session");
            call("session/load", Map.of("sessionId", session, "cwd", workspace.toString(), "mcpServers", List.of()));
        }

        @Override
        public void prompt(UUID session, Position position, String context) throws IOException, InterruptedException {
            String payload = json.writeValueAsString(Map.of("position", position.name(), "context", context == null ? "" : context));
            JsonNode result = call("session/prompt", Map.of("sessionId", session,
                    "prompt", List.of(Map.of("type", "text", "text", payload))));
            if (!result.path("stopReason").asText().equals("end_turn")) {
                throw new IOException("Unexpected ACP completion");
            }
        }

        @Override
        public String clarification() {
            return lastMessage != null && "needs_clarification".equals(lastMessage.path("kind").asText())
                    ? lastMessage.path("questionText").asText() : null;
        }

        @Override
        public int executeCommand() throws IOException, InterruptedException {
            return call("command/run", Map.of()).path("exitCode").asInt(-1);
        }

        private JsonNode call(String method, Map<String, ?> parameters) throws IOException, InterruptedException {
            int id = ++sequence;
            lastMessage = null;
            writer.write(json.writeValueAsString(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", parameters)));
            writer.newLine();
            writer.flush();
            FutureTask<JsonNode> response = new FutureTask<>(() -> {
                for (String line; (line = reader.readLine()) != null;) {
                    JsonNode next = json.readTree(line);
                    if (next.path("method").asText().equals("session/update")) {
                        JsonNode update = next.path("params").path("update");
                        if (update.path("sessionUpdate").asText().equals("agent_message_chunk")) {
                            lastMessage = json.readTree(update.path("content").path("text").asText());
                        }
                    }
                    if (next.path("id").asInt(-1) == id) {
                        if (next.has("error")) throw new IOException("Agent " + method + ": " + next.path("error").path("message").asText());
                        if (!next.has("result")) throw new IOException("Agent response has no result");
                        return next.path("result");
                    }
                }
                throw new IOException("Agent closed stdout");
            });
            Thread.ofVirtual().start(response);
            try {
                return response.get(30, TimeUnit.SECONDS);
            } catch (ExecutionException | TimeoutException failure) {
                throw new IOException("Agent request failed: " + method, failure);
            } finally {
                response.cancel(true);
            }
        }

        @Override
        public boolean isAlive() { return process.isAlive(); }

        @Override
        public void close() {
            terminate(process.toHandle());
        }
    }
}
