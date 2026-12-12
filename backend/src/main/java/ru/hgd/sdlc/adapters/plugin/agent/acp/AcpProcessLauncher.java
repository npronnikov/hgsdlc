package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Component
public class AcpProcessLauncher {
    private static final Duration PROCESS_TERMINATION_WAIT = Duration.ofSeconds(2);
    // Run path: same handshake cap as the assistant path (AssistantAcpSessionStore) — a hung agent must not block a run forever.
    private static final Duration DEFAULT_HANDSHAKE_TIMEOUT = Duration.ofSeconds(240);

    private final SettingsService settingsService;
    private final ObjectMapper objectMapper;

    public AcpProcessLauncher(SettingsService settingsService, ObjectMapper objectMapper) {
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
    }

    public StartedAcpProcess start(
            String codingAgent,
            Path workspaceRoot,
            UUID contextId,
            List<String> additionalCliArgs,
            Map<String, String> environment,
            Path stderrDumpPath
    ) {
        return start(codingAgent, workspaceRoot, contextId, additionalCliArgs, environment, stderrDumpPath, DEFAULT_HANDSHAKE_TIMEOUT);
    }

    public StartedAcpProcess start(
            String codingAgent,
            Path workspaceRoot,
            UUID contextId,
            List<String> additionalCliArgs,
            Map<String, String> environment,
            Duration initializationTimeout
    ) {
        return launch(codingAgent, workspaceRoot, contextId, additionalCliArgs, environment, null, initializationTimeout, false);
    }

    public StartedAcpProcess start(
            String codingAgent,
            Path workspaceRoot,
            UUID contextId,
            List<String> additionalCliArgs,
            Map<String, String> environment,
            Path stderrDumpPath,
            Duration initializationTimeout
    ) {
        return launch(codingAgent, workspaceRoot, contextId, additionalCliArgs, environment, stderrDumpPath, initializationTimeout, true);
    }

    private StartedAcpProcess launch(String codingAgent, Path workspaceRoot, UUID contextId,
                                     List<String> additionalCliArgs, Map<String, String> environment,
                                     Path stderrDumpPath, Duration initializationTimeout, boolean run) {
        String command = appendCliArgs(settingsService.getRuntimeAgentLaunchCommand(codingAgent), additionalCliArgs);
        Process process = null;
        AcpClientSideConnection connection = null;
        try {
            Files.createDirectories(workspaceRoot);
            ProcessBuilder builder = new ProcessBuilder(ProcessShells.bashCommand(command));
            builder.directory(workspaceRoot.toFile());
            if (environment != null) {
                builder.environment().putAll(environment);
            }
            configureProcessEnvironment(builder, contextId, codingAgent, workspaceRoot);
            Supplier<Map<String, Object>> sessionMeta = run
                    ? configureRunStorage(builder.environment(), codingAgent, workspaceRoot.toAbsolutePath().normalize())
                    : null;
            ProcessShells.configureBashEnvironment(builder);
            process = builder.start();
            connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper, codingAgent, sessionMeta);
            connection.initialize(initializationTimeout);
            return new StartedAcpProcess(command, process, connection);
        } catch (IOException ex) {
            cleanupFailedSpawn(process, connection, stderrDumpPath);
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Failed to start ACP process: " + ex.getMessage());
        } catch (RuntimeException ex) {
            cleanupFailedSpawn(process, connection, stderrDumpPath);
            throw ex instanceof AcpRuntimeException
                    ? ex
                    : new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Failed to initialize ACP process: " + ex.getMessage());
        }
    }

    void configureProcessEnvironment(ProcessBuilder builder, UUID contextId, String codingAgent, Path workspaceRoot) {
        builder.environment().put("HGSDLC_ACP_RUN_ID", contextId.toString());
        builder.environment().put("HGSDLC_ACP_WORKSPACE_ROOT", workspaceRoot.toString());
        if ("codex".equals(TextUtil.normalize(codingAgent))) {
            Path codexHome = workspaceRoot.resolve(".codex-home");
            if (Files.isSymbolicLink(codexHome)) {
                throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Codex home must not be a symbolic link");
            }
            inheritCodexAuth(builder.environment(), codexHome);
            builder.environment().put("CODEX_HOME", codexHome.toString());
        }
    }

    private Supplier<Map<String, Object>> configureRunStorage(Map<String, String> env, String codingAgent, Path root) throws IOException {
        String agent = TextUtil.normalize(codingAgent);
        switch (agent) {
            case "qwen", "gigacode" -> {
                Path runtime = storageDirectory(root, "." + agent, "runtime");
                env.put("QWEN_RUNTIME_DIR", runtime.toString());
                if ("gigacode".equals(agent)) {
                    env.put("GIGACODE_RUNTIME_DIR", runtime.toString());
                }
            }
            case "claude" -> {
                String original = env.getOrDefault("CLAUDE_CONFIG_DIR", "");
                Path source = original.isBlank()
                        ? Path.of(env.getOrDefault("HOME", System.getProperty("user.home")), ".claude")
                        : Path.of(original);
                env.putIfAbsent("CLAUDE_SECURESTORAGE_CONFIG_DIR", original);
                env.put("CLAUDE_CONFIG_DIR", storageDirectory(root, ".claude-profile").toString());
                Path settings = root.resolve(source).resolve("settings.json").normalize();
                return () -> claudeSessionMeta(settings, root);
            }
        }
        return null;
    }

    private Map<String, Object> claudeSessionMeta(Path source, Path root) {
        try {
            if (!Files.isRegularFile(source) || source.toRealPath().startsWith(root.toRealPath())) {
                return null;
            }
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_SETTINGS_READ_FAILED", "Cannot resolve Claude user settings.json");
        }
        ObjectNode user = readClaudeSettings(source, "user");
        if (user.get("env") instanceof ObjectNode env) {
            env.remove(List.of("CLAUDE_CONFIG_DIR", "CLAUDE_SECURESTORAGE_CONFIG_DIR", "CLAUDE_CODE_PROJECT_DIR_NAME"));
            // ACP settings outrank the project files. Leave their values to Claude, including local overrides.
            for (String file : List.of("settings.json", "settings.local.json")) {
                Path project = root.resolve(".claude").resolve(file);
                if (Files.isRegularFile(project)) {
                    readClaudeSettings(project, "project").path("env").fieldNames().forEachRemaining(env::remove);
                }
            }
        }
        return Map.of("claudeCode", Map.of("options", Map.of("settings", user)));
    }

    private ObjectNode readClaudeSettings(Path path, String scope) {
        try (var input = Files.newInputStream(path);
             var parser = objectMapper.getFactory().createParser(input)) {
            if (parser.nextToken() == null) {
                return objectMapper.createObjectNode();
            }
            ObjectNode settings = objectMapper.readerFor(ObjectNode.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(parser);
            if (settings != null && (!settings.has("env") || settings.get("env").isObject())) {
                return settings;
            }
        } catch (IOException ex) {
            // Jackson diagnostics can include credentials from the input.
        }
        throw new AcpRuntimeException("ACP_SETTINGS_READ_FAILED", "Cannot read Claude " + scope + " " + path.getFileName());
    }

    private Path storageDirectory(Path root, String... names) throws IOException {
        Path directory = root;
        for (String name : names) {
            directory = directory.resolve(name);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectory(directory);
            }
        }
        return directory;
    }

    public void stop(StartedAcpProcess started) {
        if (started == null) {
            return;
        }
        closeAndStop(started.process(), started.connection());
    }

    public void stopProcessTree(Process process) {
        if (process == null) {
            return;
        }
        terminateCapturedProcessTree(captureProcessTree(process.toHandle()));
    }

    // The failed spawn never enters the manager's `processes`, so nothing else would reap it:
    // dump the tail, then kill the whole tree so the agent can't outlive the failure.
    // The tree must be terminated before close(): close()'s Process.destroy() slams the
    // pipes first and the agent would die of SIGPIPE before its TERM handler runs.
    private void cleanupFailedSpawn(Process process, AcpClientSideConnection connection, Path stderrDumpPath) {
        List<ProcessHandle> processTree = process == null
                ? List.of()
                : captureProcessTree(process.toHandle());
        try {
            if (connection != null) {
                AcpStderrLogWriter.write(stderrDumpPath, connection.takeStderrTail());
            }
        } finally {
            terminateCapturedProcessTree(processTree);
            if (connection != null) {
                connection.close();
            }
        }
    }

    private void closeAndStop(Process process, AcpClientSideConnection connection) {
        List<ProcessHandle> processTree = process == null
                ? List.of()
                : captureProcessTree(process.toHandle());
        try {
            if (connection != null) {
                connection.close();
            }
        } finally {
            terminateCapturedProcessTree(processTree);
        }
    }

    private String appendCliArgs(String command, List<String> additionalCliArgs) {
        if (additionalCliArgs == null || additionalCliArgs.isEmpty()) {
            return command;
        }
        StringBuilder result = new StringBuilder(command == null ? "" : command);
        for (String arg : additionalCliArgs) {
            result.append(' ').append(shellQuote(arg));
        }
        return result.toString();
    }

    private String shellQuote(String value) {
        return "'" + (value == null ? "" : value.replace("'", "'\"'\"'")) + "'";
    }

    private void inheritCodexAuth(Map<String, String> environment, Path targetCodexHome) {
        Path sourceCodexHome = sourceCodexHome(environment);
        Path sourceAuth = sourceCodexHome.resolve("auth.json");
        Path targetAuth = targetCodexHome.resolve("auth.json");
        if (!Files.exists(sourceAuth) || sourceAuth.normalize().equals(targetAuth.normalize()) || Files.exists(targetAuth)) {
            return;
        }
        try {
            Files.createDirectories(targetCodexHome);
            Files.copy(sourceAuth, targetAuth, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Failed to prepare Codex auth: " + ex.getMessage());
        }
    }

    private Path sourceCodexHome(Map<String, String> environment) {
        String configuredHome = TextUtil.trimToNull(environment.get("CODEX_HOME"));
        if (configuredHome != null) {
            return Path.of(configuredHome);
        }
        return Path.of(System.getProperty("user.home")).resolve(".codex");
    }

    private List<ProcessHandle> captureProcessTree(ProcessHandle handle) {
        List<ProcessHandle> processTree = new ArrayList<>(handle.descendants()
                .sorted(Comparator.comparing(ProcessHandle::pid).reversed())
                .toList());
        processTree.add(handle);
        return processTree;
    }

    private void terminateCapturedProcessTree(List<ProcessHandle> processTree) {
        for (ProcessHandle handle : processTree) {
            if (handle.isAlive()) {
                handle.destroy();
            }
        }
        if (waitForExit(processTree, PROCESS_TERMINATION_WAIT)) {
            return;
        }
        for (ProcessHandle handle : processTree) {
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
        }
        if (!waitForExit(processTree, PROCESS_TERMINATION_WAIT)) {
            throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", "ACP process tree did not stop");
        }
    }

    private boolean waitForExit(List<ProcessHandle> processTree, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (processTree.stream().anyMatch(ProcessHandle::isAlive)) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return false;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    public record StartedAcpProcess(
            String command,
            Process process,
            AcpClientSideConnection connection
    ) {
    }
}
