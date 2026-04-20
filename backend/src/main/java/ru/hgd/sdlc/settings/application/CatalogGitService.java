package ru.hgd.sdlc.settings.application;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.common.ValidationException;

@Service
public class CatalogGitService {
    private final ConcurrentHashMap<String, ReentrantLock> mirrorLocks = new ConcurrentHashMap<>();

    /**
     * Resolves the local mirror path and syncs it with the remote repository.
     *
     * @param repoUrl       remote catalog repository URL
     * @param branch        branch to sync
     * @param workspaceRoot workspace root (obtained from SettingsService by the caller)
     * @return local mirror path, ready for scanning
     */
    public Path syncAndGetMirrorPath(String repoUrl, String branch, String workspaceRoot)
            throws IOException, InterruptedException {
        Path mirrorPath = resolveCatalogMirrorPath(workspaceRoot, repoUrl);
        ReentrantLock lock = mirrorLocks.computeIfAbsent(mirrorPath.toString(), (key) -> new ReentrantLock());
        lock.lock();
        try {
            syncMirror(repoUrl, branch, mirrorPath);
        } finally {
            lock.unlock();
        }
        return mirrorPath;
    }

    Path resolveCatalogMirrorPath(String workspaceRoot, String repoUrl) {
        Path root = Paths.get(workspaceRoot).toAbsolutePath().normalize();
        String suffix = Integer.toHexString(repoUrl.toLowerCase(Locale.ROOT).hashCode());
        return root.resolve(".catalog-repo").resolve(suffix);
    }

    private void syncMirror(String repoUrl, String branch, Path mirrorPath) throws IOException, InterruptedException {
        try {
            syncMirrorWithRecovery(repoUrl, branch, mirrorPath);
            return;
        } catch (ValidationException ex) {
            if (!isGitAuthorizationError(ex.getMessage())) {
                throw ex;
            }
        }
        String anonymousRepoUrl = toAnonymousRepoUrl(repoUrl);
        if (anonymousRepoUrl.equals(repoUrl)) {
            throw new ValidationException("Git authorization failed for repository: " + repoUrl);
        }
        syncMirrorWithRecovery(anonymousRepoUrl, branch, mirrorPath);
    }

    private void syncMirrorWithRecovery(String repoUrl, String branch, Path mirrorPath) throws IOException, InterruptedException {
        try {
            syncMirrorInternal(repoUrl, branch, mirrorPath);
        } catch (ValidationException ex) {
            if (!isGitRepositoryCorruptionError(ex.getMessage())) {
                throw ex;
            }
            recreateMirror(repoUrl, branch, mirrorPath);
        }
    }

    private void syncMirrorInternal(String repoUrl, String branch, Path mirrorPath) throws IOException, InterruptedException {
        Files.createDirectories(mirrorPath.getParent());
        if (!Files.isDirectory(mirrorPath.resolve(".git"))) {
            runCommand(
                    List.of("git", "clone", "--branch", branch, "--single-branch", repoUrl, mirrorPath.toString()),
                    null,
                    Duration.ofMinutes(5)
            );
        } else {
            runCommand(List.of("git", "-C", mirrorPath.toString(), "remote", "set-url", "origin", repoUrl), null, Duration.ofMinutes(1));
            runCommand(List.of("git", "-C", mirrorPath.toString(), "fetch", "--prune", "--tags", "origin"), null, Duration.ofMinutes(5));
        }
        runCommand(List.of("git", "-C", mirrorPath.toString(), "reset", "--hard"), null, Duration.ofMinutes(1));
        runCommand(List.of("git", "-C", mirrorPath.toString(), "clean", "-fd"), null, Duration.ofMinutes(1));
        runCommand(List.of("git", "-C", mirrorPath.toString(), "checkout", "-B", branch, "origin/" + branch), null, Duration.ofMinutes(1));
        runCommand(List.of("git", "-C", mirrorPath.toString(), "reset", "--hard", "origin/" + branch), null, Duration.ofMinutes(1));
        runCommand(List.of("git", "-C", mirrorPath.toString(), "clean", "-fd"), null, Duration.ofMinutes(1));
    }

    private boolean isGitAuthorizationError(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("401")
                || normalized.contains("unauthorized")
                || normalized.contains("authentication failed")
                || normalized.contains("access denied");
    }

    private boolean isGitRepositoryCorruptionError(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("unable to read sha1 file")
                || normalized.contains("missing blob")
                || normalized.contains("missing tree")
                || normalized.contains("bad object")
                || normalized.contains("object file")
                || normalized.contains("loose object")
                || normalized.contains("index file corrupt")
                || normalized.contains("not a git repository")
                || normalized.contains("corrupt");
    }

    private void recreateMirror(String repoUrl, String branch, Path mirrorPath) throws IOException, InterruptedException {
        deleteMirrorDirectory(mirrorPath);
        syncMirrorInternal(repoUrl, branch, mirrorPath);
    }

    private void deleteMirrorDirectory(Path mirrorPath) throws IOException {
        if (!Files.exists(mirrorPath)) {
            return;
        }
        try (var stream = Files.walk(mirrorPath)) {
            List<Path> paths = stream.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        }
    }

    private String toAnonymousRepoUrl(String repoUrl) {
        if (repoUrl == null || repoUrl.isBlank()) {
            return "";
        }
        try {
            URI parsed = URI.create(repoUrl.trim());
            if (!"http".equalsIgnoreCase(parsed.getScheme()) && !"https".equalsIgnoreCase(parsed.getScheme())) {
                return repoUrl;
            }
            if (parsed.getUserInfo() == null || parsed.getUserInfo().isBlank()) {
                return repoUrl;
            }
            return new URI(
                    parsed.getScheme(),
                    null,
                    parsed.getHost(),
                    parsed.getPort(),
                    parsed.getPath(),
                    parsed.getQuery(),
                    parsed.getFragment()
            ).toString();
        } catch (IllegalArgumentException | URISyntaxException ex) {
            return repoUrl;
        }
    }

    private void runCommand(List<String> command, Path workdir, Duration timeout) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command);
        if (workdir != null) {
            builder.directory(workdir.toFile());
        }
        builder.redirectErrorStream(true);
        Process process = builder.start();
        byte[] outputBytes = process.getInputStream().readAllBytes();
        boolean finished = process.waitFor(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        String output = new String(outputBytes, StandardCharsets.UTF_8);
        if (!finished) {
            process.destroyForcibly();
            throw new ValidationException("Command timed out: " + String.join(" ", command));
        }
        if (process.exitValue() != 0) {
            throw new ValidationException("Command failed (" + process.exitValue() + "): " + String.join(" ", command)
                    + ". Output: " + truncate(output, 2000));
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        if (value.length() <= max) {
            return value;
        }
        return value.substring(0, max) + "...";
    }
}
