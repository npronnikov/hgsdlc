package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@Service
public class CatalogGitService {
    private final CatalogGitCommands commands;

    public CatalogGitService(CatalogGitCommands commands) {
        this.commands = commands;
    }

    /**
     * Resolves the local mirror path and syncs it with the remote repository.
     *
     * @param repoUrl       remote catalog repository URL
     * @param branch        branch to sync
     * @param workspaceRoot workspace root (obtained from SettingsService by the caller)
     * @return local mirror path, ready for scanning
     */
    public Path syncAndGetMirrorPath(String repoUrl, String branch, String workspaceRoot)
            throws IOException {
        return syncAndGetMirrorPath(repoUrl, branch, workspaceRoot, false);
    }

    public Path syncAndGetMirrorPath(String repoUrl, String branch, String workspaceRoot, boolean forceReclone)
            throws IOException {
        Path mirrorPath = CatalogMirrorAccess.resolvePath(workspaceRoot, repoUrl);
        syncMirror(repoUrl, branch, mirrorPath, forceReclone);
        return mirrorPath;
    }

    private void syncMirror(String repoUrl, String branch, Path mirrorPath, boolean forceReclone)
            throws IOException {
        try {
            syncMirrorInternal(repoUrl, branch, mirrorPath, forceReclone);
            return;
        } catch (ValidationException ex) {
            if (!isGitAuthorizationError(ex.getMessage())) {
                throw ex;
            }
        }
        String anonymousRepoUrl = toAnonymousRepoUrl(repoUrl);
        if (anonymousRepoUrl.equals(repoUrl)) {
            throw new ValidationException("Git authorization failed for the catalog repository");
        }
        syncMirrorInternal(anonymousRepoUrl, branch, mirrorPath, forceReclone);
    }

    private void syncMirrorInternal(String repoUrl, String branch, Path mirrorPath, boolean forceReclone)
            throws IOException {
        Files.createDirectories(mirrorPath.getParent());
        if (forceReclone && Files.exists(mirrorPath)) {
            deleteDirectory(mirrorPath);
        }
        if (!Files.isDirectory(mirrorPath.resolve(".git"))) {
            cloneMirror(repoUrl, branch, mirrorPath);
        } else {
            runCommand(List.of("git", "-C", mirrorPath.toString(), "remote", "set-url", "origin", repoUrl), mirrorPath.getParent(), Duration.ofMinutes(1));
            try {
                runCommand(List.of("git", "-C", mirrorPath.toString(), "fetch", "--prune", "--tags", "origin"), mirrorPath.getParent(), Duration.ofMinutes(5));
            } catch (ValidationException ex) {
                // Corrupt local mirror — delete and re-clone from scratch
                deleteDirectory(mirrorPath);
                cloneMirror(repoUrl, branch, mirrorPath);
            }
        }
        runCommand(List.of("git", "-C", mirrorPath.toString(), "reset", "--hard"), mirrorPath.getParent(), Duration.ofMinutes(1));
        runCommand(List.of("git", "-C", mirrorPath.toString(), "clean", "-fd"), mirrorPath.getParent(), Duration.ofMinutes(1));
        runCommand(List.of("git", "-C", mirrorPath.toString(), "checkout", "-B", branch, "origin/" + branch), mirrorPath.getParent(), Duration.ofMinutes(1));
        runCommand(List.of("git", "-C", mirrorPath.toString(), "reset", "--hard", "origin/" + branch), mirrorPath.getParent(), Duration.ofMinutes(1));
        runCommand(List.of("git", "-C", mirrorPath.toString(), "clean", "-fd"), mirrorPath.getParent(), Duration.ofMinutes(1));
    }

    private void cloneMirror(String repoUrl, String branch, Path mirrorPath) throws IOException {
        runCommand(
                List.of("git", "clone", "--branch", branch, "--single-branch", repoUrl, mirrorPath.toString()),
                mirrorPath.getParent(),
                Duration.ofMinutes(5)
        );
    }

    private void deleteDirectory(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.delete(path);
                        } catch (IOException ex) {
                            throw new ValidationException("Failed to delete: " + path + " (" + ex.getMessage() + ")");
                        }
                    });
        }
    }

    private boolean isGitAuthorizationError(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("401")
                || normalized.contains("unauthorized")
                || normalized.contains("authorization failed")
                || normalized.contains("authentication failed")
                || normalized.contains("access denied");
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

    private void runCommand(List<String> command, Path workdir, Duration timeout) throws IOException {
        var result = commands.run(command, workdir, timeout);
        if (result.exitCode() != 0) {
            var message = isGitAuthorizationError(result.stderr())
                    ? "Git authorization failed for the catalog repository"
                    : "Catalog Git command failed (" + result.exitCode() + ")";
            throw new ValidationException(message);
        }
    }
}
