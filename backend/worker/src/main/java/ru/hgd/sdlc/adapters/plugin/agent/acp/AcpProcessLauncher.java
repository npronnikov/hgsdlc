package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentLaunchProfile;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentModelCatalog;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;
import ru.hgd.sdlc.adapters.plugin.agent.profile.GatewayModelClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.shared.ChildProcessEnvironment;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.Sandbox;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.settings.CodexRuntimeSettings;
import ru.hgd.sdlc.domain.shared.ValidationException;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

@Component
public class AcpProcessLauncher {
    private static final Logger log = LoggerFactory.getLogger(AcpProcessLauncher.class);
    private static final Duration PROCESS_TERMINATION_WAIT = Duration.ofSeconds(2);
    private static final Duration MANAGED_PROCESS_TERMINATION_WAIT = Duration.ofSeconds(10);
    // Run path: same handshake cap as the assistant path (AssistantAcpSessionStore) — a hung agent must not block a run forever.
    private static final Duration DEFAULT_HANDSHAKE_TIMEOUT = Duration.ofSeconds(240);

    private final AgentProfile profile;
    private final GatewayModelClient gateway;
    // Each launcher owns one immutable operator profile, including the endpoint for each agent.
    private record CachedCatalog(long revision, AgentModelCatalog models) {}
    private final ToLongFunction<String> publishedRevision;
    private final Map<String, CachedCatalog> catalogs = new ConcurrentHashMap<>();
    private final AcpProcessSettings settings;
    private final ObjectMapper objectMapper;
    private final WorkerRunProcesses workerProcesses;
    private final ConcurrentLinkedQueue<DeferredCleanup> deferredCleanups = new ConcurrentLinkedQueue<>();

    @Autowired
    public AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper,
            ObjectProvider<WorkerRunProcesses> workerProcesses, AgentProfile profile, GatewayModelClient gateway,
            WorkerModelCatalogStore store) {
        this(settings, objectMapper, workerProcesses.getIfAvailable(), profile, gateway, store::publishedRevision);
    }

    public AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper) {
        this(settings, objectMapper, (WorkerRunProcesses) null);
    }

    public AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper,
            WorkerRunProcesses workerProcesses) {
        this(settings, objectMapper, workerProcesses, AgentProfileLoader.load(null, "local", false), new GatewayModelClient());
    }

    public AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper, AgentProfile profile) {
        this(settings, objectMapper, (WorkerRunProcesses) null, profile, new GatewayModelClient());
    }

    public AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper,
            WorkerRunProcesses workerProcesses, AgentProfile profile, GatewayModelClient gateway) {
        this(settings, objectMapper, workerProcesses, profile, gateway, agent -> 0L);
    }

    AcpProcessLauncher(AcpProcessSettings settings, ObjectMapper objectMapper,
            WorkerRunProcesses workerProcesses, AgentProfile profile, GatewayModelClient gateway,
            ToLongFunction<String> publishedRevision) {
        this.publishedRevision = publishedRevision;
        this.gateway = gateway;
        this.profile = profile;
        this.settings = settings;
        this.objectMapper = objectMapper;
        this.workerProcesses = workerProcesses;
    }

    AgentModelCatalog discover(String agent) {
        if (!profile.usesProfile()) return null;
        try {
            return gateway.load(agent, profile.requiredConnection(agent));
        } catch (RuntimeException failure) {
            String code = "AGENT_CATALOG_TIMEOUT".equals(failure.getMessage()) ? "ACP_TIMEOUT" : "AGENT_PROFILE_INVALID";
            throw new AcpRuntimeException(code, "Gateway model discovery failed: " + agent);
        }
    }

    void publish(String agent, AgentModelCatalog catalog) {
        catalogs.put(agent, new CachedCatalog(publishedRevision.applyAsLong(agent), catalog));
    }

    AgentModelCatalog catalog(String agent) {
        if (!profile.usesProfile()) return null;
        // The shared snapshot contains ACP IDs. Rebuild CLI settings from this worker’s own gateway IDs.
        long revision = publishedRevision.applyAsLong(agent);
        return catalogs.compute(agent, (key, cached) -> {
            if (cached != null && revision <= cached.revision()) return cached;
            return new CachedCatalog(revision, discover(key));
        }).models();
    }

    boolean bindsModel(String agent) {
        return "claude".equals(TextUtil.normalize(agent)) && profile.connection("claude") != null;
    }

    public StartedAcpProcess startRun(String agent, Path root, UUID id, Path stderr) {
        return startRun(agent, root, id, stderr, DEFAULT_HANDSHAKE_TIMEOUT);
    }

    StartedAcpProcess startRun(String agent, Path root, UUID id, Path stderr, Duration timeout) {
        try (var writer = enterWriter(id)) {
            return launch(agent, root, id, Map.of(), stderr, timeout, Launch.RUN, List.of(), null, null);
        }
    }

    StartedAcpProcess startJudge(String agent, Path root, UUID id, Path stderr, List<Path> inputs) {
        try (var writer = enterWriter(id)) {
            return launch(agent, root, id, Map.of(), stderr, DEFAULT_HANDSHAKE_TIMEOUT,
                    Launch.TRANSIENT, inputs, null, null);
        }
    }

    public StartedAcpProcess startTransient(String agent, Path root, UUID id, Map<String, String> environment,
            Duration timeout) {
        try (var writer = enterWriter(id)) {
            return launch(agent, root, id, environment, null, timeout, Launch.TRANSIENT, List.of(), null, null);
        }
    }

    StartedAcpProcess startWithModel(String agent, Path root, UUID id, Path stderr, List<Path> inputs, String model) {
        try (var writer = enterWriter(id)) {
            return launch(agent, root, id, Map.of(), stderr, DEFAULT_HANDSHAKE_TIMEOUT,
                    inputs.isEmpty() ? Launch.RUN : Launch.TRANSIENT, inputs, null, model);
        }
    }

    StartedAcpProcess startProbe(String agent, Path root, UUID id, Map<String, String> environment,
            Duration timeout, AgentModelCatalog candidate) {
        try (var writer = enterWriter(id)) {
            return launch(agent, root, id, environment, null, timeout, Launch.TRANSIENT, List.of(), candidate, null);
        }
    }

    public StartedAcpProcess startAssistant(String agent, Path root, UUID id, Duration timeout) {
        try (var writer = enterWriter(id)) {
            return launch(agent, root, id, Map.of(), null, timeout, Launch.ASSISTANT, List.of(), null, null);
        }
    }

    private enum Launch { RUN, ASSISTANT, TRANSIENT }

    RunActivityRegistry.Permit enterWriter(UUID contextId) {
        try {
            return workerProcesses == null ? null : workerProcesses.activities().enterWriter(contextId);
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new AcpRuntimeException("RUN_CANCELLED", stopped.getMessage());
        }
    }

    private StartedAcpProcess launch(String codingAgent, Path workspaceRoot, UUID contextId,
            Map<String, String> environment, Path stderrDumpPath,
            Duration initializationTimeout, Launch launch, List<Path> inputs,
            AgentModelCatalog candidate, String model) {
        boolean run = launch == Launch.RUN;
        String command = settings.getRuntimeAgentLaunchCommand(codingAgent);
        Process process = null;
        AcpClientSideConnection connection = null;
        Instant startedAt = null;
        try {
            String agent = TextUtil.normalize(codingAgent);
            ProcessBuilder builder = prepareProcess(command, workspaceRoot, contextId, agent);
            Supplier<Map<String, Object>> sessionMeta = null;
            if (!run && inputs.isEmpty()) {
                materializeTransientSettings(agent, workspaceRoot);
                builder.environment().putAll(environment);
            }
            // A local Claude assistant needs its own projects directory, just as a Run does.
            if (run || !inputs.isEmpty() || profile.usesProfile() || "qwen".equals(agent) || "gigacode".equals(agent)
                    || launch == Launch.ASSISTANT && "claude".equals(agent)) {
                Map<String, String> overrides = new HashMap<>();
                sessionMeta = configureRunStorage(builder.environment(), overrides, agent, workspaceRoot.toAbsolutePath().normalize());
                builder.environment().putAll(overrides);
            } else {
                configureTransientStorage(builder.environment(), agent, workspaceRoot);
                if ("codex".equals(agent)) builder.environment().putAll(codexConfigEnvironment(workspaceRoot));
            }
            var models = candidate == null ? catalog(agent) : candidate;
            process = launchAgent(builder, command, agent, workspaceRoot, contextId, false, run, inputs, models, model);
            // The Process identity supplied by a supervisor is diagnostic.
            startedAt = process.info().startInstant().orElse(null);
            Process startedProcess = process;
            connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper, agent,
                    workerProcesses == null ? null : workerProcesses.activities(), contextId,
                    workerProcesses == null ? null : () -> confirmManagedExit(startedProcess), sessionMeta,
                    false, models, privateValues(agent, builder));
            try {
                connection.initialize(initializationTimeout);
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

    Map<String, String> hostEnvironment() {
        return System.getenv();
    }

    private ProcessBuilder prepareProcess(String command, Path workspaceRoot, UUID contextId, String agent) throws IOException {
        Files.createDirectories(workspaceRoot);
        ProcessBuilder builder = newProcessBuilder(command);
        var host = hostEnvironment();
        var environment = ChildProcessEnvironment.base(host);
        if (!profile.usesProfile() && agent != null) {
            switch (agent) {
                case "codex" -> ChildProcessEnvironment.copyDirectory(host, environment, "CODEX_HOME");
                case "claude" -> {
                    ChildProcessEnvironment.copyDirectory(host, environment, "CLAUDE_CONFIG_DIR");
                    ChildProcessEnvironment.copyDirectory(host, environment, "CLAUDE_SECURESTORAGE_CONFIG_DIR");
                }
                case "qwen" -> ChildProcessEnvironment.copyDirectory(host, environment, "QWEN_HOME");
                case "gigacode" -> ChildProcessEnvironment.copyDirectory(host, environment, "GIGACODE_HOME");
            }
        }
        ChildProcessEnvironment.install(builder, environment);
        builder.directory(workspaceRoot.toFile());
        builder.environment().put("HGSDLC_ACP_RUN_ID", contextId.toString());
        builder.environment().put("HGSDLC_ACP_WORKSPACE_ROOT", workspaceRoot.toString());
        return builder;
    }

    private void materializeTransientSettings(String agent, Path workspace) throws IOException {
        var settings = profile.settings(agent);
        if (settings == null) return;
        var directory = storageDirectory(workspace, "." + agent);
        var target = directory.resolve("settings.json");
        if (Files.isSymbolicLink(target)) throw new IOException("Unexpected temporary settings link");
        Files.writeString(target, settings.toString());
    }

    private Process launchAgent(ProcessBuilder builder, String command, String agent, Path root,
            UUID id, boolean diagnostic, boolean run, List<Path> inputs, AgentModelCatalog candidate,
            String model) throws IOException {
        var launch = new AgentLaunchProfile(profile, agent, root, objectMapper, candidate);
        boolean prepared = false;
        try {
            boolean landlock = workerProcesses != null && workerProcesses.landlock();
            launch.prepare(builder, command, diagnostic, landlock, model);
            // Profile preparation filters QWEN_* overrides. Apply Run defaults to the final CLI environment.
            if (run) configureRunMcpStartup(agent, builder.environment());
            var permissions = landlock ? Sandbox.agent(root, launch.home().toRealPath(), inputs, run) : Sandbox.service();
            prepared = true;
            var process = spawn(builder, root, id, permissions);
            launch.cleanupOnExit(process);
            return process;
        } catch (IOException | RuntimeException error) {
            if (error instanceof StartUnconfirmedException pending) {
                launch.cleanupOnExit(pending.process());
                throw pending;
            }
            launch.close();
            if (!prepared && profile.usesProfile()) {
                throw new AcpRuntimeException("AGENT_PROFILE_INVALID", "Cannot prepare selected agent profile: " + agent);
            }
            throw error;
        }
    }

    private Process spawn(ProcessBuilder builder, Path workspaceRoot, UUID contextId, Sandbox permissions) throws IOException {
        ProcessShells.configureBashEnvironment(builder);
        if (workerProcesses == null) return builder.start();
        var request = new ProcessExecutionRequest(contextId, builder.command(), workspaceRoot,
                builder.environment(), 0, null, null, false);
        return workerProcesses.spawn(request.withSandbox(permissions));
    }

    public StartedAcpProcess startDiagnostic(String command, String codingAgent, Path workspaceRoot,
            Map<String, String> overrides) throws IOException {
        UUID contextId = UUID.randomUUID();
        try (var writer = enterWriter(contextId)) {
            String agent = TextUtil.normalize(codingAgent);
            var builder = prepareProcess(workerProcesses == null ? diagnosticJob(command) : command,
                    workspaceRoot, contextId, agent);
            builder.environment().putAll(overrides);
            if ("claude".equals(agent) && !overrides.containsKey("CLAUDE_CONFIG_DIR")) {
                var isolated = storageDirectory(workspaceRoot, ".claude-diagnostic").toString();
                builder.environment().put("CLAUDE_CONFIG_DIR", isolated);
                builder.environment().put("CLAUDE_SECURESTORAGE_CONFIG_DIR", isolated);
            }
            if ("codex".equals(agent) && !profile.usesProfile()) {
                configureTransientStorage(builder.environment(), agent, workspaceRoot);
            }
            var process = launchAgent(builder, command, agent, workspaceRoot, contextId, true, false,
                    List.of(), catalog(agent), null);
            try {
                var connection = AcpClientSideConnection.forDiagnostics(process, workspaceRoot, objectMapper,
                        privateValues(agent, builder));
                return new StartedAcpProcess(command, process, connection);
            } catch (RuntimeException failure) {
                stopProcessTree(process);
                throw failure;
            }
        }
    }

    private List<String> privateValues(String agent, ProcessBuilder builder) {
        var connection = profile.connection(agent);
        if (connection == null) return List.of();
        var values = new ArrayList<String>();
        values.add(connection.baseUrl());
        var environment = builder.environment();
        for (String name : List.of("OPENAI_API_KEY", "CODEX_API_KEY", "ANTHROPIC_API_KEY", "HOME")) {
            if (environment.containsKey(name)) values.add(environment.get(name));
        }
        return values;
    }

    private String diagnosticJob(String command) {
        // Keep each diagnostic CLI in its own Bash job. Once its leader exits, Java can no longer
        // find orphaned descendants via ProcessHandle, but they can still hold our pipes open.
        return """
                set -m
                (
                %s
                ) <&0 &
                agent_pid=$!
                agent_status=0
                wait "$agent_pid" 2>/dev/null || agent_status=$?
                kill -KILL -- "-$agent_pid" 2>/dev/null || :
                exit "$agent_status"
                """.formatted(command);
    }

    private void configureTransientStorage(Map<String, String> environment, String agent, Path root) {
        if ("codex".equals(agent)) {
            configureTransientCodex(environment, root.resolve(RunWorkspacePaths.AGENT_STORAGE.get(agent)));
        }
    }

    private Supplier<Map<String, Object>> configureRunStorage(Map<String, String> worker, Map<String, String> env,
            String agent, Path root) throws IOException {
        String relative = RunWorkspacePaths.AGENT_STORAGE.get(agent);
        if (relative == null) return null;
        Path storage = storageDirectory(root, relative);
        switch (agent) {
            case "codex" -> {
                if (!profile.usesProfile()) linkRunCodexAuth(sourceCodexHome(worker), root, storage.resolve("auth.json"));
                env.put("CODEX_HOME", storage.toString());
                env.putAll(codexConfigEnvironment(root));
            }
            case "qwen", "gigacode" -> configureQwenStorage(worker, env, agent, storage);
            case "claude" -> {
                return new ClaudeRunProfile(objectMapper, root, profile).configure(worker, env, storage);
            }
        }
        return null;
    }

    Map<String, String> modelProbeEnvironment(String agent, Path root) throws IOException {
        if ("codex".equals(agent)) return codexConfigEnvironment(root);
        if (!"qwen".equals(agent) && !"gigacode".equals(agent)) return Map.of();
        var storage = storageDirectory(root, RunWorkspacePaths.AGENT_STORAGE.get(agent)).toString();
        return "gigacode".equals(agent) ? Map.of("GIGACODE_RUNTIME_DIR", storage)
                : Map.of("QWEN_RUNTIME_DIR", storage);
    }

    private void configureQwenStorage(Map<String, String> worker, Map<String, String> env, String agent, Path storage) throws IOException {
        Path profile = storageDirectory(storage, "profile");
        Files.deleteIfExists(profile.resolve("settings.json"));
        String personal = "gigacode".equals(agent) ? "GIGACODE_HOME" : "QWEN_HOME";
        var user = Path.of(worker.getOrDefault("HOME", System.getProperty("user.home")));
        var original = Path.of(worker.getOrDefault(personal, user.resolve("." + agent).toString()));
        if (!this.profile.usesProfile() && Files.isDirectory(original) && !original.toRealPath().startsWith(storage.toRealPath())) {
            profile = original.toRealPath();
        }
        env.put(personal, profile.toString());
        env.put("gigacode".equals(agent) ? "GIGACODE_RUNTIME_DIR" : "QWEN_RUNTIME_DIR", storage.toString());
    }

    // One Run process can serve multiple sessions, even when only a later node uses MCP.
    private void configureRunMcpStartup(String agent, Map<String, String> env) throws IOException {
        if ("qwen".equals(agent)) {
            env.put("QWEN_CODE_LEGACY_MCP_BLOCKING", "1");
        } else if ("codex".equals(agent)) {
            ObjectNode config = objectMapper.readValue(env.get("CODEX_CONFIG"), ObjectNode.class);
            // Zero lets each MCP server use its own startup timeout.
            if (!config.has("mcp_optional_startup_grace_ms")) {
                config.put("mcp_optional_startup_grace_ms", 0);
                env.put("CODEX_CONFIG", config.toString());
            }
        }
    }

    private Map<String, String> codexConfigEnvironment(Path root) throws IOException {
        Path dir = root.resolve(".codex");
        Path settings = dir.resolve("settings.json");
        if (Files.isSymbolicLink(dir) || Files.isSymbolicLink(settings)) {
            throw new IOException("Unexpected Codex settings link");
        }
        // The worker prepares .codex-home/config.toml. A separate project layer would override Run defaults.
        Files.deleteIfExists(dir.resolve("config.toml"));
        if (Files.notExists(settings)) return Map.of("CODEX_CONFIG", "{}");
        try {
            return Map.of("CODEX_CONFIG", CodexRuntimeSettings.normalize(Files.readString(settings)));
        } catch (ValidationException ex) {
            throw new AcpRuntimeException("ACP_SETTINGS_READ_FAILED", ex.getMessage());
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_SETTINGS_READ_FAILED", "Cannot read Codex Runtime settings");
        }
    }

    private Path storageDirectory(Path root, String relative) throws IOException {
        Path directory = root;
        for (Path name : Path.of(relative)) {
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
            stopUnmanaged(started, null);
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
        if (hasManagedGroup(started.process())) {
            cleanupManagedFailedSpawn(started, stderrDumpPath, startupFailure);
        } else {
            stopUnmanaged(started, stderrDumpPath);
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
        dumpStderr(started, stderrDumpPath);
        try {
            if (started.connection() != null) {
                started.connection().closeTransport();
            } else {
                closeManagedPipes(started.process());
            }
        } catch (RuntimeException failure) {
            log.warn("Failed to close ACP transport after confirmed exit", failure);
        }
    }

    private void dumpStderr(StartedAcpProcess started, Path stderrDumpPath) {
        if (stderrDumpPath != null && started.connection() != null) {
            try {
                AcpStderrLogWriter.write(stderrDumpPath, started.connection().takeStderrTail());
            } catch (RuntimeException failure) {
                log.warn("Failed to dump ACP stderr during cleanup", failure);
            }
        }
    }

    private void stopUnmanaged(StartedAcpProcess started, Path stderrDumpPath) {
        var process = started.process();
        List<ProcessHandle> processTree = process == null ? List.of() : captureProcessTree(process.toHandle());
        dumpStderr(started, stderrDumpPath);
        // Closing stdin can block on a writer if the agent has stopped reading ACP requests.
        try {
            terminateCapturedProcessTree(processTree);
        } finally {
            closeUnmanagedConnection(started.connection());
        }
    }

    private void closeUnmanagedConnection(AcpClientSideConnection connection) {
        if (connection != null) {
            try {
                connection.close();
            } catch (RuntimeException failure) {
                log.warn("Failed to close unmanaged ACP connection during cleanup", failure);
            }
        }
    }

    Identity managedWorker() {
        return workerProcesses == null ? null : workerProcesses.identity();
    }

    public boolean hasManagedGroup(Process process) {
        return workerProcesses != null && process != null && workerProcesses.manages(process);
    }

    void afterTaskExit(Process process, Runnable cleanup) {
        if (hasManagedGroup(process)) {
            workerProcesses.afterTaskExit(process, cleanup);
        }
    }

    public WorkerRunProcesses.Task beginTask() {
        return workerProcesses == null ? null : workerProcesses.beginTask(MANAGED_PROCESS_TERMINATION_WAIT);
    }

    boolean hasUnconfirmedProcesses(UUID owner) {
        return workerProcesses != null && workerProcesses.activities().hasUnconfirmedProcesses(owner);
    }

    RunActivityRegistry.Permit tryBeginCleanupWithProcessRecovery(UUID owner) {
        return workerProcesses == null ? null : workerProcesses.activities().tryBeginCleanupWithProcessRecovery(owner);
    }

    boolean confirmCleanupProcesses(UUID owner) {
        if (workerProcesses == null) {
            return false;
        }
        try {
            return workerProcesses.stopCleanupProcesses(owner, MANAGED_PROCESS_TERMINATION_WAIT);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException failure) {
            log.debug("ACP ticket cleanup still pending for {}", owner, failure);
            return false;
        }
    }

    public void deferCleanup(StartedAcpProcess started, Runnable afterStop) {
        var pending = new DeferredCleanup(started, afterStop);
        deferredCleanups.add(pending);
        afterTaskExit(started.process(), () -> {
            stopManaged(started);
            deferredCleanups.remove(pending);
            pending.complete();
        });
    }

    void deferProbeCleanup(UUID owner, StartedAcpProcess started, Runnable afterStop) {
        deferredCleanups.add(new DeferredCleanup(owner, started, afterStop));
    }

    public void retryDeferredCleanup() {
        for (int remaining = deferredCleanups.size(); remaining > 0; remaining--) {
            DeferredCleanup pending = deferredCleanups.poll();
            if (pending == null) {
                return;
            }
            if (pending.owner() != null) {
                if (!retryProbeCleanup(pending)) {
                    deferredCleanups.add(pending);
                }
                continue;
            }
            try {
                stopManaged(pending.started());
            } catch (ManagedStopUnconfirmed unconfirmed) {
                deferredCleanups.add(pending);
                continue;
            }
            completeDeferredCleanup(pending);
        }
    }

    private boolean retryProbeCleanup(DeferredCleanup pending) {
        try (var cleanup = tryBeginCleanupWithProcessRecovery(pending.owner())) {
            if (cleanup == null) {
                return false;
            }
            if (pending.started() != null) {
                stopManaged(pending.started());
            }
            if (!confirmCleanupProcesses(pending.owner())) {
                return false;
            }
            completeDeferredCleanup(pending);
            return true;
        } catch (RuntimeException failure) {
            log.debug("ACP model probe cleanup still pending", failure);
            return false;
        }
    }

    private void completeDeferredCleanup(DeferredCleanup pending) {
        try {
            pending.complete();
        } catch (RuntimeException failure) {
            log.warn("ACP post-stop cleanup failed ({})", failure.getClass().getSimpleName());
        }
    }

    private void confirmManagedExit(Process process) {
        boolean interrupted = Thread.interrupted();
        try {
            workerProcesses.stopAndConfirm(process, MANAGED_PROCESS_TERMINATION_WAIT);
        } catch (InterruptedException stopped) {
            interrupted = true;
            throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", "ACP process group stop was interrupted");
        } catch (IOException | RuntimeException failure) {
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

    private void linkRunCodexAuth(Path sourceHome, Path runRoot, Path target) throws IOException {
        Path source = sourceHome.resolve("auth.json").normalize();
        if (Files.notExists(source, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) return;
            // Logout removed the worker file. Remove only our link before switching to environment auth.
            if (!source.isAbsolute() || source.startsWith(runRoot) || !Files.isSymbolicLink(target)
                    || !Files.readSymbolicLink(target).equals(source)
                    || (Files.exists(source.getParent()) && source.getParent().toRealPath().startsWith(runRoot.toRealPath()))) {
                throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Unexpected Codex auth link");
            }
            Files.delete(target);
            return;
        }
        if (!source.isAbsolute() || source.startsWith(runRoot) || !Files.isRegularFile(source)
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

    private void configureTransientCodex(Map<String, String> environment, Path targetCodexHome) {
        if (Files.isSymbolicLink(targetCodexHome)) {
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Codex home must not be a symbolic link");
        }
        Path sourceAuth = sourceCodexHome(environment).resolve("auth.json");
        environment.put("CODEX_HOME", targetCodexHome.toString());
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
        return Path.of(environment.getOrDefault("HOME", System.getProperty("user.home"))).resolve(".codex");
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

    private record DeferredCleanup(UUID owner, StartedAcpProcess started, Runnable afterStop,
                                   java.util.concurrent.atomic.AtomicBoolean completed) {
        private DeferredCleanup(StartedAcpProcess started, Runnable afterStop) {
            this(null, started, afterStop);
        }

        private DeferredCleanup(UUID owner, StartedAcpProcess started, Runnable afterStop) {
            this(owner, started, afterStop, new java.util.concurrent.atomic.AtomicBoolean());
        }

        private void complete() {
            if (completed.compareAndSet(false, true)) {
                afterStop.run();
            }
        }
    }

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
