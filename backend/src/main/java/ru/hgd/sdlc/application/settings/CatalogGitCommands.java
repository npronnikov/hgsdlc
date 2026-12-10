package ru.hgd.sdlc.application.settings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@Component
public class CatalogGitCommands {
    private static final Logger log = LoggerFactory.getLogger(CatalogGitCommands.class);
    private final ProcessExecutionPort processes;

    public CatalogGitCommands(ProcessExecutionPort processes) {
        this.processes = processes;
    }

    public ProcessExecutionResult run(List<String> command, Path workspace, Duration timeout) throws IOException {
        Path output = Files.createTempDirectory("hgsdlc-catalog-git-");
        Path stdout = output.resolve("stdout");
        Path stderr = output.resolve("stderr");
        try {
            return processes.execute(new ProcessExecutionRequest(CatalogMirrorAccess.ACTIVITY_ID, command,
                    workspace, Map.of("GIT_TERMINAL_PROMPT", "0"), Math.toIntExact(timeout.toSeconds()),
                    stdout, stderr, false, 512 * 1024L));
        } finally {
            try {
                FileSystemUtils.deleteRecursively(output);
            } catch (IOException cleanup) {
                log.warn("Could not remove temporary catalog Git output ({})", cleanup.getClass().getSimpleName());
            }
        }
    }
}
