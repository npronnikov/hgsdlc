package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class RunGitCommandRunner {

    private final ProcessExecutionPort processExecutionPort;
    private final GitOperationProperties gitOperationProperties;

    public RunGitCommandRunner(ProcessExecutionPort processExecutionPort, GitOperationProperties gitOperationProperties) {
        this.processExecutionPort = processExecutionPort;
        this.gitOperationProperties = gitOperationProperties;
    }

    public CommandResult runGitCommand(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            Map<String, String> environment,
            int timeoutSeconds,
            Path stdoutPath,
            Path stderrPath
    ) throws IOException {
        ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                new ProcessExecutionPort.ProcessExecutionRequest(
                        runId,
                        command,
                        workingDirectory,
                        environment,
                        timeoutSeconds,
                        stdoutPath,
                        stderrPath,
                        true));
        return new CommandResult(
                result.exitCode(),
                result.stdout(),
                result.stderr(),
                result.stdoutPath(),
                result.stderrPath());
    }

    public CommandResult runGitCommand(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            int timeoutSeconds,
            Path stdoutPath,
            Path stderrPath
    ) throws IOException {
        return runGitCommand(runId, command, workingDirectory, Map.of(), timeoutSeconds, stdoutPath, stderrPath);
    }

    public CommandResult runGitCommand(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            Path stdoutPath,
            Path stderrPath
    ) throws IOException {
        return runGitCommand(
                runId,
                command,
                workingDirectory,
                gitOperationProperties.getTimeoutSeconds(),
                stdoutPath,
                stderrPath);
    }
}
