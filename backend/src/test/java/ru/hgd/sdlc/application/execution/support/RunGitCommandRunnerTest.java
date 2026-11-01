package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RunGitCommandRunnerTest {

    @TempDir
    Path tempDir;

    @Test
    void commandWithoutExplicitTimeoutUsesGitTimeout() throws IOException {
        ProcessExecutionPort port = mock(ProcessExecutionPort.class);
        GitOperationProperties properties = properties(600);
        RunGitCommandRunner runner = new RunGitCommandRunner(port, properties);

        stubExecution(port);
        runner.runGitCommand(UUID.randomUUID(), List.of("git", "status"), tempDir,
                tempDir.resolve("out.log"), tempDir.resolve("err.log"));

        assertEquals(600, capturedRequest(port).timeoutSeconds());
    }

    @Test
    void commandWithExplicitTimeoutKeepsThatValue() throws IOException {
        ProcessExecutionPort port = mock(ProcessExecutionPort.class);
        GitOperationProperties properties = properties(600);
        RunGitCommandRunner runner = new RunGitCommandRunner(port, properties);

        stubExecution(port);
        runner.runGitCommand(UUID.randomUUID(), List.of("git", "status"), tempDir, 42,
                tempDir.resolve("out.log"), tempDir.resolve("err.log"));

        assertEquals(42, capturedRequest(port).timeoutSeconds());
    }

    private static GitOperationProperties properties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }

    private static void stubExecution(ProcessExecutionPort port) throws IOException {
        when(port.execute(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(0, "", "", "", ""));
    }

    private static ProcessExecutionPort.ProcessExecutionRequest capturedRequest(ProcessExecutionPort port)
            throws IOException {
        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> captor = ArgumentCaptor.forClass(
                ProcessExecutionPort.ProcessExecutionRequest.class);
        org.mockito.Mockito.verify(port).execute(captor.capture());
        return captor.getValue();
    }
}
