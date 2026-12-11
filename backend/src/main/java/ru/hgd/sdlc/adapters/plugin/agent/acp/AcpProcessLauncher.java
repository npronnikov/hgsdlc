package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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
        return start(codingAgent, workspaceRoot, contextId, additionalCliArgs, environment, null, initializationTimeout);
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
        String command = appendCliArgs(settingsService.getRuntimeAgentLaunchCommand(codingAgent), additionalCliArgs);
        Process process = null;
        AcpClientSideConnection connection = null;
        try {
            Files.createDirectories(workspaceRoot);
            ProcessBuilder builder = new ProcessBuilder(ProcessShells.bashCommand(command));
            builder.directory(workspaceRoot.toFile());
            configureProcessEnvironment(builder, contextId, codingAgent, workspaceRoot);
            if (environment != null) {
                builder.environment().putAll(environment);
            }
            ProcessShells.configureBashEnvironment(builder);
            process = builder.start();
            connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper, codingAgent);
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
            inheritCodexAuth(builder.environment(), codexHome);
            builder.environment().put("CODEX_HOME", codexHome.toString());
        }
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
        while (processTree.stream().anyMatch(AcpProcessLauncher::isBlockingExit)) {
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

    // A defunct (zombie) child is already dead: only its parent can reap it, and
    // SIGKILL cannot remove it. Waiting for it would always end in
    // ACP_COMPLETION_STOP_UNCONFIRMED, leaking the capacity slot (sber/hgsdlc#117).
    private static boolean isBlockingExit(ProcessHandle handle) {
        return handle.isAlive() && !isZombie(handle);
    }

    private static boolean isZombie(ProcessHandle handle) {
        try {
            return statStateIsZombie(Files.readString(Path.of("/proc/" + handle.pid() + "/stat")));
        } catch (IOException | RuntimeException ex) {
            // No /proc (non-Linux) or the process vanished between checks: fall back
            // to isAlive() so a genuinely live process still blocks the exit wait.
            return false;
        }
    }

    // /proc/<pid>/stat: "pid (comm) state ..." — comm may contain spaces and
    // parentheses, so the state field is taken after the LAST closing paren.
    static boolean statStateIsZombie(String stat) {
        int commEnd = stat == null ? -1 : stat.lastIndexOf(')');
        return commEnd >= 0 && stat.length() > commEnd + 2 && stat.charAt(commEnd + 2) == 'Z';
    }

    public record StartedAcpProcess(
            String command,
            Process process,
            AcpClientSideConnection connection
    ) {
    }
}
