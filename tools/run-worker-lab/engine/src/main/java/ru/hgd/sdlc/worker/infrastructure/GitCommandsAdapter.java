package ru.hgd.sdlc.worker.infrastructure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.port.out.RunPublicationPort;

@Component
public class GitCommandsAdapter implements RunPublicationPort {
    public String run(Path cwd, String... arguments) throws IOException, InterruptedException {
        return invoke(cwd, false, arguments);
    }

    @Override
    public String prepareCommit(Path repository, UUID runId) throws IOException, InterruptedException {
        run(repository, "add", "--all");
        if (!run(repository, "status", "--porcelain").isEmpty()) {
            run(repository, "commit", "-m", "Lab result " + runId);
        }
        return run(repository, "rev-parse", "HEAD");
    }

    @Override
    public String readRemote(Path repository, Path origin, String ref) throws IOException, InterruptedException {
        String answer = run(repository, "ls-remote", "--refs", origin.toString(), ref);
        return answer.isBlank() ? "" : answer.split("\\s+", 2)[0];
    }

    @Override
    public void requireAncestor(Path repository, String previous, String wanted) throws IOException, InterruptedException {
        run(repository, "merge-base", "--is-ancestor", previous, wanted);
    }

    @Override
    public void pushFixture(Path cwd, Path origin, String ref, String expected, String target)
            throws IOException, InterruptedException {
        invoke(cwd, true, "push", "--force-with-lease=" + ref + ":" + expected, origin.toString(), target + ":" + ref);
    }

    private String invoke(Path cwd, boolean receiverHook, String... arguments) throws IOException, InterruptedException {
        Path log = Files.createTempFile("worker-lab-git-", ".log");
        Process process = null;
        try {
            List<String> command = new ArrayList<>(List.of("git", "-c", "user.name=Worker Lab",
                    "-c", "user.email=worker-lab@example.invalid"));
            if (!receiverHook) command.addAll(List.of("-c", "core.hooksPath=/dev/null"));
            command.addAll(List.of(arguments));
            ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile())
                    .redirectErrorStream(true).redirectOutput(log.toFile());
            builder.environment().keySet().removeIf(key -> key.startsWith("GIT_"));
            builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
            builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
            builder.environment().put("GIT_ALLOW_PROTOCOL", "file");
            builder.environment().put("GIT_TERMINAL_PROMPT", "0");
            process = builder.start();
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                throw new IOException("Git command timed out: " + arguments[0]);
            }
            String output = Files.readString(log).strip();
            if (process.exitValue() != 0) {
                throw new IOException("Git " + arguments[0] + " failed: " + output);
            }
            return output;
        } finally {
            if (process != null && process.isAlive()) {
                var descendants = process.descendants().toList();
                descendants.forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.onExit().join();
                descendants.forEach(child -> child.onExit().join());
            }
            Files.deleteIfExists(log);
        }
    }
}
