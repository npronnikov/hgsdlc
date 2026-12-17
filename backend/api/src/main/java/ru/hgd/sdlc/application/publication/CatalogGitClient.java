package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.TemporaryCatalogCheckout;
import ru.hgd.sdlc.application.settings.CatalogGitCommands;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Component
public class CatalogGitClient {
    private static final String DEFAULT_PUSH_USER = "x-access-token";
    private static final String AUTH_FAILURE = "Git authorization failed for the catalog repository";
    private final RuntimeSettingsAssembler runtimeSettings;
    private final CatalogGitCommands commands;

    public CatalogGitClient(RuntimeSettingsAssembler runtimeSettings, CatalogGitCommands commands) {
        this.runtimeSettings = runtimeSettings;
        this.commands = commands;
    }

    public TemporaryCatalogCheckout checkout(String repoUrl, String branch, String gitUsername, String token)
            throws IOException, InterruptedException {
        var credentials = new LinkedHashSet<Map<String, String>>();
        var supplied = authentication(repoUrl, null, null);
        var configured = authentication(repoUrl, gitUsername, token);
        if (!supplied.isEmpty()) {
            credentials.add(supplied);
        }
        if (!configured.isEmpty()) {
            credentials.add(configured);
        }
        credentials.add(Map.of());
        for (Map<String, String> authentication : credentials) {
            TemporaryCatalogCheckout checkout = new TemporaryCatalogCheckout();
            try {
                runGitWithOutput(List.of("git", "clone", "--single-branch", "--branch", branch, "--",
                        remoteUrl(repoUrl), checkout.path().toString()), authentication);
                return checkout;
            } catch (ValidationException ex) {
                checkout.close();
                if (!AUTH_FAILURE.equals(ex.getMessage())) {
                    throw ex;
                }
            } catch (IOException | InterruptedException | RuntimeException ex) {
                checkout.close();
                throw ex;
            }
        }
        throw new ValidationException(AUTH_FAILURE);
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
        runGitWithOutput(List.of("git", "-C", repoPath.toString(), "config", "user.name", username));
        runGitWithOutput(List.of("git", "-C", repoPath.toString(), "config", "user.email", email));
    }

    public void pushBranch(Path repoPath, String repoUrl, String gitUsername, String scmApiToken, String branchName)
            throws IOException, InterruptedException {
        runGitWithOutput(List.of("git", "-C", repoPath.toString(), "push", "--set-upstream", "origin", branchName),
                authentication(repoUrl, gitUsername, scmApiToken));
    }

    public Optional<String> remoteBranchCommit(String repoUrl, String gitUsername, String token, String branchName)
            throws IOException, InterruptedException {
        String ref = "refs/heads/" + branchName;
        return runGitWithOutput(List.of("git", "ls-remote", "--refs", "--", remoteUrl(repoUrl), ref),
                authentication(repoUrl, gitUsername, token)).lines()
                .filter(line -> line.endsWith("\t" + ref))
                .map(line -> line.substring(0, line.indexOf('\t')))
                .findFirst();
    }

    public void fetchCommit(Path repoPath, String repoUrl, String username, String token, String sha)
            throws IOException, InterruptedException {
        runGitWithOutput(List.of("git", "-C", repoPath.toString(), "fetch", "origin", sha),
                authentication(repoUrl, username, token));
    }

    public String runGitWithOutput(List<String> command) throws IOException, InterruptedException {
        return runGitWithOutput(command, Map.of());
    }

    public String runGitWithOutput(List<String> command, Map<String, String> environment)
            throws IOException, InterruptedException {
        var result = commands.run(command, null, Duration.ofMinutes(5), environment);
        if (result.exitCode() != 0) {
            String stderr = result.stderr().toLowerCase(Locale.ROOT);
            if (stderr.contains("authentication failed") || stderr.contains("authorization failed")
                    || stderr.contains("could not read username") || stderr.contains("access denied")
                    || stderr.contains("unauthorized") || stderr.contains("requested url returned error: 401")
                    || stderr.contains("requested url returned error: 403")) {
                throw new ValidationException(AUTH_FAILURE);
            }
            throw new ValidationException("Catalog Git command failed (" + result.exitCode() + ")");
        }
        return result.stdout();
    }

    private String remoteUrl(String repoUrl) {
        URI uri = httpUri(repoUrl);
        if (uri == null || uri.getRawUserInfo() == null) {
            return repoUrl;
        }
        try {
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getPath(), uri.getQuery(), uri.getFragment()).toString();
        } catch (URISyntaxException ex) {
            throw new ValidationException("Invalid catalog repository URL");
        }
    }

    private Map<String, String> authentication(String repoUrl, String username, String token) {
        URI uri = httpUri(repoUrl);
        if (uri == null) {
            return Map.of();
        }
        String credentials = token != null && !token.isBlank()
                ? (username == null || username.isBlank() ? DEFAULT_PUSH_USER : username) + ":" + token
                : uri.getUserInfo();
        if (credentials == null || credentials.isBlank()) {
            return Map.of();
        }
        return Map.of("GIT_CONFIG_COUNT", "1", "GIT_CONFIG_KEY_0", "http.extraHeader",
                "GIT_CONFIG_VALUE_0", "Authorization: Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
    }

    private URI httpUri(String repoUrl) {
        try {
            URI uri = URI.create(repoUrl);
            return "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()) ? uri : null;
        } catch (IllegalArgumentException ex) {
            if (repoUrl.startsWith("http://") || repoUrl.startsWith("https://")) {
                throw new ValidationException("Invalid catalog repository URL");
            }
            return null;
        }
    }
}
