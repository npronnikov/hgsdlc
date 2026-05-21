package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

@Component
public class CatalogGitClient {

    private static final String DEFAULT_PUSH_USER = "x-access-token";

    private final SettingsService settingsService;

    public CatalogGitClient(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    public void syncMirror(String repoUrl, String branch, Path mirrorPath) throws IOException, InterruptedException {
        Files.createDirectories(mirrorPath.getParent());
        if (!Files.isDirectory(mirrorPath.resolve(".git"))) {
            runGit(List.of("git", "clone", "--branch", branch, "--single-branch", repoUrl, mirrorPath.toString()));
            return;
        }
        runGit(List.of("git", "-C", mirrorPath.toString(), "remote", "set-url", "origin", repoUrl));
        runGit(List.of("git", "-C", mirrorPath.toString(), "fetch", "--prune", "--tags", "origin"));
    }

    public void checkoutOrCreateBranch(Path repoPath, String branch) throws IOException, InterruptedException {
        try {
            runGit(List.of("git", "-C", repoPath.toString(), "checkout", branch));
        } catch (ValidationException ex) {
            runGit(List.of("git", "-C", repoPath.toString(), "checkout", "-B", branch, "origin/" + branch));
        }
    }

    public void configureGitIdentity(Path repoPath) throws IOException, InterruptedException {
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String username = settings.localGitUsername();
        String email = settings.localGitEmail();
        if (username == null || username.isBlank()) {
            username = SettingsService.DEFAULT_LOCAL_GIT_USERNAME;
        }
        if (email == null || email.isBlank()) {
            email = SettingsService.DEFAULT_LOCAL_GIT_EMAIL;
        }
        runGit(List.of("git", "-C", repoPath.toString(), "config", "user.name", username));
        runGit(List.of("git", "-C", repoPath.toString(), "config", "user.email", email));
    }

    public void pushBranch(Path repoPath, String repoUrl, String gitUsername, String scmApiToken, String branchName)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git", "-C", repoPath.toString()));
        if (isHttpRepoUrl(repoUrl) && scmApiToken != null && !scmApiToken.isBlank()) {
            String user = (gitUsername == null || gitUsername.isBlank()) ? DEFAULT_PUSH_USER : gitUsername;
            command.add("-c");
            command.add("http.extraHeader=Authorization: Basic " + encodeBasicAuth(user, scmApiToken));
        }
        command.addAll(List.of("push", "--set-upstream", "origin", branchName));
        runGit(command);
    }

    public String runGitWithOutput(List<String> command) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        Process process = builder.start();
        byte[] outputBytes = process.getInputStream().readAllBytes();
        boolean finished = process.waitFor(5, TimeUnit.MINUTES);
        String output = new String(outputBytes, StandardCharsets.UTF_8);
        if (!finished) {
            process.destroyForcibly();
            throw new ValidationException("Git command timed out");
        }
        if (process.exitValue() != 0) {
            throw new ValidationException("Git command failed: " + TextUtil.truncate(output, 2000));
        }
        return output;
    }

    public static Path resolveCatalogRepoPath(String workspaceRoot, String repoUrl) {
        String suffix = Integer.toHexString(repoUrl.toLowerCase(Locale.ROOT).hashCode());
        return Path.of(workspaceRoot).toAbsolutePath().normalize().resolve(".catalog-repo").resolve(suffix);
    }

    private void runGit(List<String> command) throws IOException, InterruptedException {
        runGitWithOutput(command);
    }

    private boolean isHttpRepoUrl(String repoUrl) {
        if (repoUrl == null || repoUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(repoUrl);
            String scheme = uri.getScheme();
            return "https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String encodeBasicAuth(String username, String token) {
        String value = username + ":" + token;
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
