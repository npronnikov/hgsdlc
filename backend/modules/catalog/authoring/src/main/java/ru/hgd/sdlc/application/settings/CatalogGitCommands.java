package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionResult;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

@Component
public class CatalogGitCommands {
    private static final int OUTPUT_LIMIT = 512 * 1024;
    private final CatalogOperations operations;

    public CatalogGitCommands(CatalogOperations operations) {
        this.operations = operations;
        TemporaryCatalogCheckout.cleanAbandoned();
    }

    public ProcessExecutionResult run(List<String> command, Path workspace, Duration timeout,
                                      Map<String, String> environment) throws IOException, InterruptedException {
        operations.checkCurrent();
        var builder = new ProcessBuilder(command);
        if (workspace != null) {
            builder.directory(workspace.toFile());
        }
        var git = builder.environment();
        git.clear();
        git.put("PATH", Arrays.stream(System.getenv().getOrDefault("PATH", "").split(File.pathSeparator))
                .filter(CatalogGitCommands::absolutePath)
                .collect(Collectors.joining(File.pathSeparator)));
        String systemRoot = System.getenv("SystemRoot");
        if (systemRoot != null && absolutePath(systemRoot)) {
            git.put("SystemRoot", systemRoot);
        }
        git.putAll(environment);
        git.put("GIT_TERMINAL_PROMPT", "0");
        Process process = builder.start();
        try (var readers = Executors.newVirtualThreadPerTaskExecutor()) {
            var stdout = readers.submit(() -> readOutput(process.getInputStream()));
            var stderr = readers.submit(() -> readOutput(process.getErrorStream()));
            try {
                process.getOutputStream().close();
                if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    throw new IOException("Catalog Git command timed out");
                }
                var result = new ProcessExecutionResult(process.exitValue(), stdout.get(5, TimeUnit.SECONDS),
                        stderr.get(5, TimeUnit.SECONDS), null, null);
                operations.checkCurrent();
                return result;
            } catch (ExecutionException | TimeoutException ex) {
                throw new IOException("Could not read catalog Git command output");
            } finally {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                try {
                    if (process.isAlive()) {
                        process.destroyForcibly();
                        process.waitFor(5, TimeUnit.SECONDS);
                    }
                } finally {
                    process.getInputStream().close();
                    process.getErrorStream().close();
                }
            }
        }
    }

    private static boolean absolutePath(String path) {
        try {
            return Path.of(path).isAbsolute();
        } catch (InvalidPathException ignored) {
            return false;
        }
    }

    private String readOutput(InputStream stream) throws IOException {
        try (stream) {
            var output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                int remaining = OUTPUT_LIMIT - output.size();
                if (remaining > 0) {
                    output.write(buffer, 0, Math.min(remaining, count));
                }
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }
}
