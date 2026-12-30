package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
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

    CommandResult readWorkBranch(Path repositoryRoot) throws IOException {
        return readRevision(repositoryRoot, List.of("--abbrev-ref", "HEAD"));
    }

    CommandResult readCheckpointCommit(Path repositoryRoot, String ref) throws IOException {
        return readRevision(repositoryRoot, List.of("--verify", "--end-of-options", ref + "^{commit}"));
    }

    private CommandResult readRevision(Path repositoryRoot, List<String> revisionArguments) throws IOException {
        Path gitDirectory = repositoryRoot.resolve(".git");
        if (!Files.isDirectory(gitDirectory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Workspace repository has no local Git directory");
        }
        var command = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "protocol.allow=never",
                "--git-dir=" + gitDirectory, "--work-tree=" + repositoryRoot, "rev-parse"));
        command.addAll(revisionArguments);

        // Inspect only local Git metadata. The Run may have closed admission for writers.
        Path output = Files.createTempDirectory("hgsdlc-checkpoint-read-");
        Path stdout = output.resolve("stdout");
        Path stderr = output.resolve("stderr");
        try {
            var result = processExecutionPort.execute(new ProcessExecutionPort.ProcessExecutionRequest(
                    null, command, repositoryRoot, Map.of("GIT_NO_LAZY_FETCH", "1", "GIT_NO_REPLACE_OBJECTS", "1"),
                    gitOperationProperties.getTimeoutSeconds(), stdout, stderr, false, 4096)
                    .withSandbox(ProcessExecutionPort.Sandbox.project(repositoryRoot)));
            return new CommandResult(result.exitCode(), result.stdout(), result.stderr(), null, null);
        } finally {
            Files.deleteIfExists(stdout);
            Files.deleteIfExists(stderr);
            Files.deleteIfExists(output);
        }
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
        return execute(runId, command, workingDirectory, workingDirectory, environment, timeoutSeconds, stdoutPath, stderrPath, true);
    }

    CommandResult runGitCommandAfterCancellation(UUID runId, List<String> command, Path workingDirectory,
            Path stdoutPath, Path stderrPath) throws IOException {
        // The continuation already holds a writer permit while status is still CANCELLED.
        return execute(runId, command, workingDirectory, workingDirectory, Map.of(), gitOperationProperties.getTimeoutSeconds(),
                stdoutPath, stderrPath, false);
    }

    public CommandResult runWorkspaceGitCommand(UUID runId, List<String> command, Path workingDirectory, Path workspace,
            Map<String, String> environment, int timeoutSeconds, Path stdoutPath, Path stderrPath) throws IOException {
        return execute(runId, command, workingDirectory, workspace, environment, timeoutSeconds, stdoutPath, stderrPath, true);
    }

    private CommandResult execute(UUID runId, List<String> command, Path workingDirectory, Path workspace,
            Map<String, String> environment,
            int timeoutSeconds, Path stdoutPath, Path stderrPath, boolean cancelOnRunCancellation) throws IOException {
        ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                new ProcessExecutionPort.ProcessExecutionRequest(
                        runId,
                        command,
                        workingDirectory,
                        environment,
                        timeoutSeconds,
                        stdoutPath,
                        stderrPath,
                        cancelOnRunCancellation).withSandbox(ProcessExecutionPort.Sandbox.project(workspace)));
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
