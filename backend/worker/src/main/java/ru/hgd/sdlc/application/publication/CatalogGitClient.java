package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.CatalogGitCommands;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.time.Duration;

@Component
public class CatalogGitClient {

    private static final String DEFAULT_PUSH_USER = "x-access-token";

    private final RuntimeSettingsAssembler runtimeSettings;

    private final CatalogGitCommands commands;

    public CatalogGitClient(RuntimeSettingsAssembler runtimeSettings, CatalogGitCommands commands) {
        this.runtimeSettings = runtimeSettings;
        this.commands = commands;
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
        SettingsService.RuntimeSettings settings = runtimeSettings.getRuntimeSettings();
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
        addHttpAuthentication(command, repoUrl, gitUsername, scmApiToken);
        command.addAll(List.of("push", "--set-upstream", "origin", branchName));
        runGit(command);
    }

    boolean remoteBranchHasCommit(String repoUrl, String gitUsername, String token,
                                  String branchName, String commitSha) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        addHttpAuthentication(command, repoUrl, gitUsername, token);
        String ref = "refs/heads/" + branchName;
        command.addAll(List.of("ls-remote", "--refs", "--", repoUrl, ref));
        return runGitWithOutput(command).lines().anyMatch((commitSha + "\t" + ref)::equals);
    }

    private void addHttpAuthentication(List<String> command, String repoUrl, String gitUsername, String token) {
        if (isHttpRepoUrl(repoUrl) && token != null && !token.isBlank()) {
            String user = (gitUsername == null || gitUsername.isBlank()) ? DEFAULT_PUSH_USER : gitUsername;
            command.add("-c");
            command.add("http.extraHeader=Authorization: Basic " + encodeBasicAuth(user, token));
        }
    }

    public String runGitWithOutput(List<String> command) throws IOException, InterruptedException {
        var result = commands.run(command, null, Duration.ofMinutes(5));
        if (result.exitCode() != 0) {
            throw new ValidationException("Catalog Git command failed (" + result.exitCode() + ")");
        }
        return result.stdout();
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
