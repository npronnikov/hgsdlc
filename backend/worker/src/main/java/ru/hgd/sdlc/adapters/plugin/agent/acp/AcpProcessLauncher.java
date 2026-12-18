package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.adapters.plugin.shared.OpenCodeRunMarker;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Component
public class AcpProcessLauncher {
    private static final Logger log = LoggerFactory.getLogger(AcpProcessLauncher.class);
    private static final Duration PROCESS_TERMINATION_WAIT = Duration.ofSeconds(2);
    private static final Duration MANAGED_PROCESS_TERMINATION_WAIT = Duration.ofSeconds(10);
    // Run path: same handshake cap as the assistant path (AssistantAcpSessionStore) — a hung agent must not block a run forever.
    private static final Duration DEFAULT_HANDSHAKE_TIMEOUT = Duration.ofSeconds(240);

    private final AcpProcessSettings settings;
    private final ObjectMapper objectMapper;
    private final WorkerRunProcesses workerProcesses;
    private final ConcurrentLinkedQueue<DeferredCleanup> deferredCleanups = new ConcurrentLinkedQueue<>();

    @Autowired
    public AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper,
            ObjectProvider<WorkerRunProcesses> workerProcesses) {
        this(settings, objectMapper, workerProcesses.getIfAvailable());
    }

    public AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper) {
        this(settings, objectMapper, (WorkerRunProcesses) null);
    }

    public AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper,
            WorkerRunProcesses workerProcesses) {
        this.settings = settings;
        this.objectMapper = objectMapper;
        this.workerProcesses = workerProcesses;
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
        return launch(codingAgent, workspaceRoot, contextId, additionalCliArgs, environment, null,
                initializationTimeout, false);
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
        return launch(codingAgent, workspaceRoot, contextId, additionalCliArgs, environment, stderrDumpPath,
                initializationTimeout, true);
    }

    private StartedAcpProcess launch(String codingAgent, Path workspaceRoot, UUID contextId,
            List<String> additionalCliArgs, Map<String, String> environment, Path stderrDumpPath,
            Duration initializationTimeout, boolean run) {
        try (var writer = enterWriter(contextId)) {
            return startAdmitted(codingAgent, workspaceRoot, contextId, additionalCliArgs, environment, stderrDumpPath,
                    initializationTimeout, run, null);
        }
    }

    // A Final Judge has no Run row whose retention pass could consume an OpenCode marker.
    StartedAcpProcess startOpenCodeJudge(Path workspaceRoot, UUID contextId, List<String> additionalCliArgs,
            Map<String, String> environment, Path stderrDumpPath) {
        return launch("opencode", workspaceRoot, contextId, additionalCliArgs, environment, stderrDumpPath,
                DEFAULT_HANDSHAKE_TIMEOUT, false);
    }

    StartedAcpProcess startOpenCodeCleanup(Path temp, UUID id, String expectedDigest, Duration timeout) {
        try (var writer = enterWriter(id)) {
            return startAdmitted("opencode", temp, id, List.of(), Map.of(), null, timeout, false, expectedDigest);
        }
    }

    RunActivityRegistry.Permit enterWriter(UUID contextId) {
        try {
            return workerProcesses == null ? null : workerProcesses.activities().enterWriter(contextId);
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new AcpRuntimeException("RUN_CANCELLED", stopped.getMessage());
        }
    }

    private StartedAcpProcess startAdmitted(String codingAgent, Path workspaceRoot, UUID contextId,
            List<String> additionalCliArgs, Map<String, String> environment, Path stderrDumpPath,
            Duration initializationTimeout, boolean run, String expectedDigest) {
        String baseCommand = settings.getRuntimeAgentLaunchCommand(codingAgent);
        String command = appendCliArgs(baseCommand, additionalCliArgs);
        Process process = null;
        AcpClientSideConnection connection = null;
        Instant startedAt = null;
        try {
            Files.createDirectories(workspaceRoot);
            ProcessBuilder builder = newProcessBuilder(command);
            builder.directory(workspaceRoot.toFile());
            Map<String, String> overrides = new HashMap<>(environment == null ? Map.of() : environment);
            // Resolve profiles against the worker environment before applying MCP overrides.
            Supplier<Map<String, Object>> sessionMeta = run
                    ? configureRunStorage(builder.environment(), overrides, codingAgent, workspaceRoot.toAbsolutePath().normalize())
                    : null;
            if (expectedDigest != null && !expectedDigest.equals(OpenCodeRunMarker.digest(baseCommand, builder.environment()))) {
                throw new IOException("OpenCode profile changed since Run launch");
            }
            Path marker = run && "opencode".equals(TextUtil.normalize(codingAgent))
                    ? OpenCodeRunMarker.prepare(workspaceRoot.toAbsolutePath().normalize(), baseCommand,
                            builder.environment(), Boolean.parseBoolean(builder.environment().get("HGSDLC_OPENCODE_RUN_DB")))
                    : null;
            builder.environment().putAll(overrides);
            configureProcessEnvironment(builder, contextId, codingAgent, workspaceRoot, run);
            ProcessShells.configureBashEnvironment(builder);
            process = workerProcesses == null
                    ? builder.start()
                    : workerProcesses.spawn(new ProcessExecutionRequest(contextId, builder.command(), workspaceRoot,
                            builder.environment(), 0, null, null, false));
            // The Process identity supplied by a supervisor is diagnostic.
            startedAt = process.info().startInstant().orElse(null);
            Process startedProcess = process;
            connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper, codingAgent,
                    workerProcesses == null ? null : workerProcesses.activities(), contextId,
                    workerProcesses == null ? null : () -> confirmManagedExit(startedProcess), sessionMeta);
            try {
                connection.initialize(initializationTimeout);
                if (marker != null) {
                    connection.requireOpenCodeSessionCleanup();
                    if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) Files.createFile(marker);
                    if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) != 0) {
                        throw new IOException("Invalid OpenCode marker");
                    }
                }
            } catch (RuntimeException failure) {
                throw new InitializationFailure(failure);
            }
            return new StartedAcpProcess(command, process, connection, startedAt);
        } catch (ProcessCancelledException stopped) {
            cleanupFailedSpawn(new StartedAcpProcess(command, process, connection, startedAt), stderrDumpPath, stopped);
            throw new AcpRuntimeException("RUN_CANCELLED", stopped.getMessage());
        } catch (StartUnconfirmedException uncertain) {
            cleanupManagedFailedSpawn(new StartedAcpProcess(command, uncertain.process(), null), stderrDumpPath, uncertain);
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "ACP process startup could not be confirmed");
        } catch (IOException ex) {
            cleanupFailedSpawn(new StartedAcpProcess(command, process, connection, startedAt), stderrDumpPath, ex);
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Failed to start ACP process: " + ex.getMessage());
        } catch (RuntimeException ex) {
            cleanupFailedSpawn(new StartedAcpProcess(command, process, connection, startedAt), stderrDumpPath, ex);
            throw ex instanceof AcpRuntimeException
                    ? ex
                    : new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Failed to initialize ACP process: " + ex.getMessage());
        }
    }

    ProcessBuilder newProcessBuilder(String command) {
        return new ProcessBuilder(ProcessShells.bashCommand(command));
    }

    void configureProcessEnvironment(ProcessBuilder builder, UUID contextId, String codingAgent, Path workspaceRoot) {
        configureProcessEnvironment(builder, contextId, codingAgent, workspaceRoot, false);
    }

    private void configureProcessEnvironment(ProcessBuilder builder, UUID contextId, String codingAgent, Path workspaceRoot,
            boolean run) {
        builder.environment().put("HGSDLC_ACP_RUN_ID", contextId.toString());
        builder.environment().put("HGSDLC_ACP_WORKSPACE_ROOT", workspaceRoot.toString());
        if (!run && "codex".equals(TextUtil.normalize(codingAgent))) {
            Path codexHome = workspaceRoot.resolve(".codex-home");
            if (Files.isSymbolicLink(codexHome)) {
                throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Codex home must not be a symbolic link");
            }
            inheritCodexAuth(builder.environment(), codexHome);
            builder.environment().put("CODEX_HOME", codexHome.toString());
        }
    }

    private void rejectProfileOverrides(String agent, Map<String, String> environment) {
        List<String> protectedKeys = switch (agent) {
            case "opencode" -> List.of("OPENCODE_DB", "XDG_DATA_HOME", "XDG_STATE_HOME", "XDG_CONFIG_HOME",
                    "HGSDLC_OPENCODE_RUN_DB");
            case "codex" -> List.of("CODEX_HOME");
            case "claude" -> List.of("CLAUDE_CONFIG_DIR", "CLAUDE_SECURESTORAGE_CONFIG_DIR");
            case "qwen" -> List.of("QWEN_HOME");
            case "gigacode" -> List.of("GIGACODE_HOME");
            default -> List.of();
        };
        for (String key : environment.keySet()) {
            String name = java.io.File.separatorChar == '\\' ? key.toUpperCase(java.util.Locale.ROOT) : key;
            if ("HOME".equals(name) || protectedKeys.contains(name)) {
                throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Cannot override worker profile paths");
            }
        }
    }

    private Supplier<Map<String, Object>> configureRunStorage(Map<String, String> worker, Map<String, String> env,
            String codingAgent, Path root) throws IOException {
        String agent = TextUtil.normalize(codingAgent);
        rejectProfileOverrides(agent, env);
        switch (agent) {
            case "codex" -> {
                linkRunCodexAuth(sourceCodexHome(worker), root);
                env.put("CODEX_HOME", root.resolve(".codex-home").toString());
            }
            case "qwen", "gigacode" -> {
                Path runtime = storageDirectory(root, "." + agent, "runtime");
                env.put("QWEN_RUNTIME_DIR", runtime.toString());
                if ("gigacode".equals(agent)) {
                    env.put("GIGACODE_RUNTIME_DIR", runtime.toString());
                }
            }
            case "claude" -> {
                String original = worker.getOrDefault("CLAUDE_CONFIG_DIR", "");
                Path source = original.isBlank()
                        ? Path.of(worker.getOrDefault("HOME", System.getProperty("user.home")), ".claude")
                        : Path.of(original);
                env.put("CLAUDE_SECURESTORAGE_CONFIG_DIR", worker.getOrDefault("CLAUDE_SECURESTORAGE_CONFIG_DIR", original));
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
        }
        // ACP settings outrank the project files. Leave their values to Claude, including local overrides.
        for (String file : List.of("settings.json", "settings.local.json")) {
            Path project = root.resolve(".claude").resolve(file);
            if (!Files.isRegularFile(project)) {
                continue;
            }
            ObjectNode settings = readClaudeSettings(project, "project");
            if (user.get("env") instanceof ObjectNode env) {
                settings.path("env").fieldNames().forEachRemaining(env::remove);
            }
            for (String key : List.of("model", "apiKeyHelper")) {
                if (settings.has(key)) user.remove(key);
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

    static final class InitializationFailure extends AcpRuntimeException {
        InitializationFailure(RuntimeException cause) {
            super(cause instanceof AcpRuntimeException error ? error.getErrorCode() : "ACP_PROCESS_START_FAILED",
                    cause instanceof AcpRuntimeException ? cause.getMessage() : "Failed to initialize ACP process: " + cause.getMessage(),
                    cause instanceof AcpRuntimeException error ? error.getDetails() : Map.of());
            initCause(cause);
        }
    }

    public void stop(StartedAcpProcess started) {
        if (started == null) {
            return;
        }
        if (hasManagedGroup(started.process())) {
            stopManaged(started);
        } else {
            closeAndStopUnmanaged(started.process(), started.connection());
        }
    }

    public void stopProcessTree(Process process) {
        if (process == null) {
            return;
        }
        if (hasManagedGroup(process)) {
            confirmManagedExit(process);
        } else {
            terminateCapturedProcessTree(captureProcessTree(process.toHandle()));
        }
    }

    // The failed spawn never enters the manager's `processes`, so nothing else would reap it:
    // dump the tail, then kill the whole tree so the agent can't outlive the failure.
    // The tree must be terminated before close(): close()'s Process.destroy() slams the
    // pipes first and the agent would die of SIGPIPE before its TERM handler runs.
    private void cleanupFailedSpawn(StartedAcpProcess started, Path stderrDumpPath, Exception startupFailure) {
        Process process = started.process();
        AcpClientSideConnection connection = started.connection();
        if (hasManagedGroup(process)) {
            cleanupManagedFailedSpawn(started, stderrDumpPath, startupFailure);
            return;
        }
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

    private void cleanupManagedFailedSpawn(StartedAcpProcess started, Path stderrDumpPath, Exception startupFailure) {
        try {
            stopManaged(started, stderrDumpPath);
        } catch (ManagedStopUnconfirmed unconfirmed) {
            dumpStderr(started, stderrDumpPath);
            unconfirmed.addSuppressed(startupFailure);
            throw unconfirmed;
        }
    }

    private void stopManaged(StartedAcpProcess started) {
        stopManaged(started, null);
    }

    private void stopManaged(StartedAcpProcess started, Path stderrDumpPath) {
        try {
            confirmManagedExit(started.process());
        } catch (AcpRuntimeException failure) {
            throw new ManagedStopUnconfirmed(started, failure);
        }
        try {
            dumpStderr(started, stderrDumpPath);
        } finally {
            if (started.connection() != null) {
                started.connection().closeTransport();
            } else {
                closeManagedPipes(started.process());
            }
        }
    }

    private void dumpStderr(StartedAcpProcess started, Path stderrDumpPath) {
        if (stderrDumpPath != null && started.connection() != null) {
            AcpStderrLogWriter.write(stderrDumpPath, started.connection().takeStderrTail());
        }
    }

    private void closeAndStopUnmanaged(Process process, AcpClientSideConnection connection) {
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

    Identity managedWorker() {
        return workerProcesses == null ? null : workerProcesses.identity();
    }

    public boolean hasManagedGroup(Process process) {
        return workerProcesses != null && process != null && workerProcesses.manages(process);
    }

    public void deferCleanup(StartedAcpProcess started, Runnable afterStop) {
        deferredCleanups.add(new DeferredCleanup(started, afterStop));
    }

    public void retryDeferredCleanup() {
        for (int remaining = deferredCleanups.size(); remaining > 0; remaining--) {
            DeferredCleanup pending = deferredCleanups.poll();
            if (pending == null) {
                return;
            }
            try {
                stopManaged(pending.started());
            } catch (ManagedStopUnconfirmed unconfirmed) {
                deferredCleanups.add(pending);
                continue;
            }
            try {
                pending.afterStop().run();
            } catch (RuntimeException failure) {
                log.warn("ACP post-stop cleanup failed ({})", failure.getClass().getSimpleName());
            }
        }
    }

    private void confirmManagedExit(Process process) {
        boolean interrupted = Thread.interrupted();
        try {
            workerProcesses.stopAndConfirm(process, MANAGED_PROCESS_TERMINATION_WAIT);
        } catch (InterruptedException stopped) {
            interrupted = true;
            throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", "ACP process group stop was interrupted");
        } catch (IOException failure) {
            var unconfirmed = new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED",
                    "ACP process exit could not be verified");
            unconfirmed.initCause(failure);
            throw unconfirmed;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void closeManagedPipes(Process process) {
        try (var stdin = process.getOutputStream();
             var stdout = process.getInputStream();
             var stderr = process.getErrorStream()) {
            // The group has already exited. The streams only hold the remaining local descriptors.
        } catch (IOException ignored) {
            // Best effort after OS exit confirmation.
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

    private void linkRunCodexAuth(Path sourceHome, Path runRoot) throws IOException {
        Path source = sourceHome.resolve("auth.json").normalize();
        Path target = storageDirectory(runRoot, ".codex-home").resolve("auth.json");
        if (Files.notExists(source, LinkOption.NOFOLLOW_LINKS) && Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!source.isAbsolute() || source.startsWith(runRoot) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || source.toRealPath().startsWith(runRoot.toRealPath())) {
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Invalid Codex auth source");
        }
        if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
            Files.createSymbolicLink(target, source);
        } else if (!Files.isSymbolicLink(target) || !Files.readSymbolicLink(target).equals(source)
                || !Files.isSameFile(target, source)) {
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Unexpected Codex auth link");
        }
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

    private record DeferredCleanup(StartedAcpProcess started, Runnable afterStop) {}

    public static final class ManagedStopUnconfirmed extends AcpRuntimeException {
        private final StartedAcpProcess started;

        ManagedStopUnconfirmed(StartedAcpProcess started, AcpRuntimeException failure) {
            super(failure.getErrorCode(), failure.getMessage());
            initCause(failure);
            this.started = started;
        }

        public StartedAcpProcess started() {
            return started;
        }
    }

    public record StartedAcpProcess(
            String command,
            Process process,
            AcpClientSideConnection connection,
            Instant startedAt
    ) {
        public StartedAcpProcess(String command, Process process, AcpClientSideConnection connection) {
            this(command, process, connection, null);
        }
    }
}
