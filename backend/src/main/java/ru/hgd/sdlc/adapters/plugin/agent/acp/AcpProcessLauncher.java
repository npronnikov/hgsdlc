package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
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
    private final WorkerRunProcesses workerProcesses;

    @Autowired
    public AcpProcessLauncher(SettingsService settingsService, ObjectMapper objectMapper,
            ObjectProvider<WorkerRunProcesses> workerProcesses) {
        this(settingsService, objectMapper, workerProcesses.getIfAvailable());
    }

    public AcpProcessLauncher(SettingsService settingsService, ObjectMapper objectMapper) {
        this(settingsService, objectMapper, (WorkerRunProcesses) null);
    }

    public AcpProcessLauncher(SettingsService settingsService, ObjectMapper objectMapper,
            WorkerRunProcesses workerProcesses) {
        this.settingsService = settingsService;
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
        try (var writer = enterWriter(contextId)) {
            return startAdmitted(codingAgent, workspaceRoot, contextId, additionalCliArgs, environment, stderrDumpPath,
                    initializationTimeout);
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
            Duration initializationTimeout) {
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
            process = workerProcesses == null
                    ? builder.start()
                    : workerProcesses.spawn(new ProcessExecutionRequest(contextId, builder.command(), workspaceRoot,
                            builder.environment(), 0, null, null, false));
            Instant startedAt = process.info().startInstant().orElse(null);
            connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper, codingAgent,
                    workerProcesses == null ? null : workerProcesses.activities(), contextId);
            connection.initialize(initializationTimeout);
            return new StartedAcpProcess(command, process, connection, startedAt);
        } catch (ProcessCancelledException stopped) {
            cleanupFailedSpawn(process, connection, stderrDumpPath);
            throw new AcpRuntimeException("RUN_CANCELLED", stopped.getMessage());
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
    private void cleanupFailedSpawn(Process process, AcpClientSideConnection connection, Path stderrDumpPath) {
        if (hasManagedGroup(process)) {
            try {
                if (connection != null) {
                    AcpStderrLogWriter.write(stderrDumpPath, connection.takeStderrTail());
                }
            } finally {
                closeAndStop(process, connection);
            }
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

    private void closeAndStop(Process process, AcpClientSideConnection connection) {
        if (hasManagedGroup(process)) {
            confirmManagedExit(process);
            if (connection != null) {
                connection.close();
            } else {
                closeManagedPipes(process);
            }
            return;
        }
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

    boolean hasManagedGroup(Process process) {
        return workerProcesses != null && process != null && workerProcesses.manages(process);
    }

    private void confirmManagedExit(Process process) {
        boolean interrupted = Thread.interrupted();
        try {
            workerProcesses.stopAndConfirm(process, PROCESS_TERMINATION_WAIT);
        } catch (InterruptedException stopped) {
            interrupted = true;
            throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", "ACP process group stop was interrupted");
        } catch (IOException failure) {
            throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", failure.getMessage());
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
            AcpClientSideConnection connection,
            Instant startedAt
    ) {
        public StartedAcpProcess(String command, Process process, AcpClientSideConnection connection) {
            this(command, process, connection, null);
        }
    }
}
