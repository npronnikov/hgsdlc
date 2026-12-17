package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessTrees;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
        terminateProcessTree(process.toHandle());
    }

    // The failed spawn never enters the manager's `processes`, so nothing else would reap it:
    // dump the tail, then kill the whole tree so the agent can't outlive the failure.
    // The tree must be terminated before close(): close()'s Process.destroy() slams the
    // pipes first and the agent would die of SIGPIPE before its TERM handler runs.
    private void cleanupFailedSpawn(Process process, AcpClientSideConnection connection, Path stderrDumpPath) {
        List<ProcessHandle> processTree = process == null
                ? List.of()
                : ProcessTrees.captureTree(process.toHandle());
        try {
            if (connection != null) {
                AcpStderrLogWriter.write(stderrDumpPath, connection.takeStderrTail());
            }
        } finally {
            terminateProcessTree(processTree);
            if (connection != null) {
                connection.close();
            }
        }
    }

    private void closeAndStop(Process process, AcpClientSideConnection connection) {
        List<ProcessHandle> processTree = process == null
                ? List.of()
                : ProcessTrees.captureTree(process.toHandle());
        try {
            if (connection != null) {
                connection.close();
            }
        } finally {
            terminateProcessTree(processTree);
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

    private void terminateProcessTree(ProcessHandle handle) {
        if (!ProcessTrees.terminateAndWait(ProcessTrees.captureTree(handle), PROCESS_TERMINATION_WAIT)) {
            throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", "ACP process tree did not stop");
        }
    }

    private void terminateProcessTree(List<ProcessHandle> processTree) {
        if (!ProcessTrees.terminateAndWait(processTree, PROCESS_TERMINATION_WAIT)) {
            throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", "ACP process tree did not stop");
        }
    }

    public record StartedAcpProcess(
            String command,
            Process process,
            AcpClientSideConnection connection
    ) {
    }
}
