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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@ConditionalOnProperty(prefix = "scm.providers.github", name = "enabled", havingValue = "true", matchIfMissing = false)
public class GithubScmApiClient implements ScmApiClient {

    private static final String SCM_PROVIDER = "github";
    private static final String DISPLAY_NAME = "GitHub";

    private final Pattern uiPrPath;
    private final Pattern apiPrPath;
    private final String defaultApiBaseUrl;
    private final boolean defaultProvider;
    private final Duration requestTimeout;

    public GithubScmApiClient(ScmProviderProperties scmProviderProperties) {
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
        try {
            Map<String, Object> payload = Map.of(
                    "title", title,
                    "head", branchName,
                    "base", defaultBranch,
                    "body", body
            );
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(scmApiBaseUrl + "/repos/" + repo.owner() + "/" + repo.repo() + "/pulls"))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer " + scmApiToken)
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return parsePrResult(response.body());
            }
            if (response.statusCode() == 422 || response.statusCode() == 409) {
                Optional<PrResult> existingPr = findExistingPullRequest(repo, defaultBranch, branchName, scmApiToken, scmApiBaseUrl, false);
                if (existingPr.isPresent()) {
                    return existingPr.get();
                }
            }
            throw new ValidationException("PR creation failed: HTTP " + response.statusCode() + " " + TextUtil.truncate(response.body(), 1000));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ValidationException("PR creation failed: " + transportFailure(ex));
        } catch (IOException ex) {
            throw new ValidationException("PR creation failed: " + transportFailure(ex));
        }
    }

    @Override
    public Optional<PrResult> findExistingPullRequest(String repoUrl, String targetBranch, String provider,
                                                     String apiBaseUrl, String token, String gitUsername,
                                                     String sourceBranch) {
        return findExistingPullRequest(parseRepoCoordinates(repoUrl), targetBranch, sourceBranch, token, apiBaseUrl, true);
    }

    @Override
    public PrState fetchPrState(
            PrCoordinates pr,
            String token,
            String provider,
            String apiBaseUrl,
            String gitUsername
    ) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .timeout(requestTimeout)
                .uri(URI.create(apiBaseUrl + "/repos/" + pr.owner() + "/" + pr.repo() + "/pulls/" + pr.number()))
                .GET()
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28");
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
        return new PrState(merged, closed, mergeCommitSha.isBlank() ? null : mergeCommitSha,
                nestedStringValue(parsed, "head", "ref"), nestedStringValue(parsed, "base", "ref"), nestedStringValue(parsed, "head", "sha"));
    }

    private Optional<PrResult> findExistingPullRequest(RepoCoordinates repo, String targetBranch, String workBranch,
                                                       String token, String apiBaseUrl, boolean recovery) {
        try {
            String head = repo.owner() + ":" + workBranch;
            String query = "state=" + (recovery ? "all" : "open") + "&head=" + urlEncode(head) + "&base=" + urlEncode(targetBranch);
            PrResult match = null;
            for (int page = 1; page <= 100; page++) {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(apiBaseUrl + "/repos/" + repo.owner() + "/" + repo.repo() + "/pulls?" + query + "&per_page=100&page=" + page))
                        .timeout(requestTimeout)
                        .header("Accept", "application/vnd.github+json")
                        .header("Authorization", "Bearer " + token)
                        .header("X-GitHub-Api-Version", "2022-11-28")
                        .GET().build();
                HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new IOException("Pull request lookup failed");
                }
                List<?> values = JSON.readValue(response.body(), List.class);
                for (Object value : values) {
                    if (!(value instanceof Map<?, ?> candidate)) continue;
                    if (recovery) {
                        String source = nestedStringValue(candidate, "head", "ref");
                        String target = nestedStringValue(candidate, "base", "ref");
                        String repository = nestedStringValue(candidate, "head", "repo", "full_name");
                        if (source == null || target == null || repository == null) throw new IOException("Incomplete PR lookup receipt");
                        if (!workBranch.equals(source) || !targetBranch.equals(target)
                                || !(repo.owner() + "/" + repo.repo()).equalsIgnoreCase(repository)) continue;
                    }
                    Object number = candidate.get("number");
                    var found = new PrResult(stringValue(candidate.get("html_url")), number instanceof Number n ? n.intValue() : null);
                    if (!recovery) return Optional.of(found);
                    if (match != null) throw new IOException("Multiple matching pull requests");
                    match = found;
                }
                if (values.size() < 100) return Optional.ofNullable(match);
            }
            throw new IOException("Pull request lookup was incomplete");
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            if (recovery) throw new ru.hgd.sdlc.domain.shared.ConflictException("SCM pull request lookup could not be confirmed");
            return Optional.empty();
        }
    }
}
