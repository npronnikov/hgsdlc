package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.RepoCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.*;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@ConditionalOnProperty(prefix = "scm.providers.gitea", name = "enabled", havingValue = "true", matchIfMissing = false)
public class GitVerseScmApiClient implements ScmApiClient {

    private static final String SCM_PROVIDER = "gitea";
    private static final String DISPLAY_NAME = "GitVerse";
    private static final String ACCEPT_HEADER = "application/json";

    private final Pattern uiPrPath;
    private final Pattern apiPrPath;
    private final String defaultApiBaseUrl;
    private final boolean defaultProvider;
    private final Duration requestTimeout;

    public GitVerseScmApiClient(ScmProviderProperties scmProviderProperties) {
        this.requestTimeout = scmProviderProperties.getRequestTimeout();
        ScmProviderProperties.Provider config = scmProviderProperties.requireProvider(SCM_PROVIDER);
        this.uiPrPath = config.uiPrPathPattern();
        this.apiPrPath = config.apiPrPathPattern();
        this.defaultApiBaseUrl = config.getDefaultApiBaseUrl();
        this.defaultProvider = config.isDefaultProvider();
    }

    @Override
    public String provider() {
        return SCM_PROVIDER;
    }

    @Override
    public String displayName() {
        return DISPLAY_NAME;
    }

    @Override
    public boolean isDefaultProvider() {
        return defaultProvider;
    }

    @Override
    public String defaultApiBaseUrl() {
        return defaultApiBaseUrl;
    }

    @Override
    public Pattern pullRequestPathPattern() {
        return uiPrPath;
    }

    @Override
    public Pattern apiPullRequestPathPattern() {
        return apiPrPath;
    }

    @Override
    public PrCoordinates pullRequestCoordinates(Matcher matcher, String path) {
        return new PrCoordinates(
                matcher.group(1),
                matcher.group(2),
                Integer.parseInt(matcher.group(3))
        );
    }

    @Override
    public PrResult createOrFindPullRequest(
            String repoUrl,
            String defaultBranch,
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
            String gitUsername,
            String branchName,
            String title,
            String body
    ) {
        if (scmApiToken == null || scmApiToken.isBlank()) {
            throw new ValidationException("scm_api_token is required for PR mode");
        }
        if (scmApiBaseUrl == null || scmApiBaseUrl.isBlank()) {
            throw new ValidationException("scm_api_base_url is required for PR mode");
        }
        RepoCoordinates repo = parseRepoCoordinates(repoUrl);
        String resolvedApiBaseUrl = resolveApiBaseUrl(scmApiBaseUrl);
        try {
            Map<String, Object> payload = Map.of(
                    "title", title,
                    "head", branchName,
                    "base", defaultBranch,
                    "body", body
            );
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(resolvedApiBaseUrl + "/repos/" + repo.owner() + "/" + repo.repo() + "/pulls"))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", ACCEPT_HEADER)
                    .header("Authorization", "Bearer " + scmApiToken)
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return parsePrResult(response.body());
            }
            if (response.statusCode() == 422 || response.statusCode() == 409) {
                Optional<PrResult> existingPr = findExistingPullRequest(repo, defaultBranch, branchName, scmApiToken, gitUsername, resolvedApiBaseUrl);
                if (existingPr.isPresent()) {
                    return existingPr.get();
                }
            }
            throw new ValidationException("PR creation failed: HTTP " + response.statusCode() + " " + TextUtil.truncate(response.body(), 1000));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ValidationException("PR creation failed: " + ex.getMessage());
        } catch (IOException ex) {
            throw new ValidationException("PR creation failed: " + ex.getMessage());
        }
    }

    @Override
    public PrState fetchPrState(
            PrCoordinates pr,
            String token,
            String provider,
            String apiBaseUrl,
            String gitUsername
    ) throws IOException, InterruptedException {
        String resolvedApiBaseUrl = resolveApiBaseUrl(apiBaseUrl);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .timeout(requestTimeout)
                .uri(URI.create(resolvedApiBaseUrl + "/repos/" + pr.owner() + "/" + pr.repo() + "/pulls/" + pr.number()))
                .GET()
                .header("Accept", ACCEPT_HEADER);
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return null;
        }
        return parsePrState(response.body());
    }

    PrState parsePrState(String body) throws IOException {
        Map<?, ?> parsed = JSON.readValue(body, Map.class);
        String state = stringValue(parsed.get("state"));
        boolean merged = Boolean.TRUE.equals(parsed.get("merged"));
        boolean closed = Boolean.TRUE.equals(parsed.get("closed"))
                || merged
                || "closed".equalsIgnoreCase(state)
                || "declined".equalsIgnoreCase(state);
        String mergeCommitSha = stringValue(parsed.get("merge_commit_sha"));
        return new PrState(merged, closed, mergeCommitSha.isBlank() ? null : mergeCommitSha);
    }

    private Optional<PrResult> findExistingPullRequest(
            RepoCoordinates repo,
            String targetBranch,
            String workBranch,
            String token,
            String gitUsername,
            String apiBaseUrl
    ) {
        try {
            String resolvedApiBaseUrl = resolveApiBaseUrl(apiBaseUrl);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(
                            resolvedApiBaseUrl
                                    + "/repos/"
                                    + repo.owner()
                                    + "/"
                                    + repo.repo()
                                    + "/pulls/"
                                    + urlEncode(targetBranch)
                                    + "/"
                                    + urlEncode(workBranch)
                    ))
                    .timeout(requestTimeout)
                    .header("Accept", ACCEPT_HEADER)
                    .header("Authorization", "Bearer " + token)
                    .GET()
                    .build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return Optional.empty();
            }
            return Optional.of(parsePrResult(response.body()));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private String resolveApiBaseUrl(String apiBaseUrl) {
        String normalized = apiBaseUrl == null ? "" : apiBaseUrl.trim();
        if (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.endsWith("/api/v1")) {
            return normalized.substring(0, normalized.length() - "/api/v1".length());
        }
        return normalized;
    }
}
