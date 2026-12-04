package ru.hgd.sdlc.lab.control;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
public class GitFixtureFactoryAdapter {
    public void prepare(Path root) throws IOException, InterruptedException {
        Files.createDirectories(root);
        for (String alias : List.of("app", "lib")) {
            Path origin = root.resolve(alias + ".git");
            Path pinned = root.resolve(alias + ".base");
            if (Files.isRegularFile(pinned) && Files.isDirectory(origin)) {
                installReceiver(origin);
                continue;
            }
            if (Files.exists(origin)) throw new IOException("Incomplete fixture in " + root);
            Path seed = Files.createTempDirectory(root, alias + "-seed-");
            git(root, "init", "--bare", origin.toString());
            git(seed, "init", "-b", "main");
            Files.writeString(seed.resolve("README.md"), "Base fixture for " + alias + "\n");
            git(seed, "add", "README.md");
            git(seed, "commit", "-m", "Base " + alias);
            git(seed, "push", origin.toString(), "HEAD:refs/heads/main");
            git(origin, "symbolic-ref", "HEAD", "refs/heads/main");
            installReceiver(origin);
            Files.writeString(pinned, git(seed, "rev-parse", "HEAD") + "\n");
        }
    }

    private void installReceiver(Path origin) throws IOException {
        Path hook = origin.resolve("hooks/post-receive");
        if (Files.exists(hook)) return;
        Files.writeString(hook, """
                #!/bin/sh
                set -eu
                while read -r old new ref; do
                    case "$ref" in
                        refs/heads/run/*|refs/heads/debug/*|refs/heads/lab/*) printf '%s %s %s\\n' "$old" "$new" "$ref" >>lab-receive.log ;;
                    esac
                done
                """, java.nio.file.StandardOpenOption.CREATE_NEW);
        Files.setPosixFilePermissions(hook, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
    }

    private String git(Path directory, String... arguments) throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Worker Lab",
                "-c", "user.email=worker-lab@example.invalid", "-c", "core.hooksPath=/dev/null"));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        builder.environment().put("GIT_ALLOW_PROTOCOL", "file");
        Process process = builder.start();
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) throw new IOException("Fixture Git command timed out");
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
            if (process.exitValue() != 0) throw new IOException(output);
            return output;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
