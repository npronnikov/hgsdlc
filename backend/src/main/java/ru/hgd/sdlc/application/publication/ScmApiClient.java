package ru.hgd.sdlc.application.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class ScmApiClient {

    private static final Logger log = LoggerFactory.getLogger(ScmApiClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final String SCM_PROVIDER_GITHUB = "github";
    public static final String SCM_PROVIDER_GITEA = "gitea";
    public static final String DEFAULT_GITHUB_API_BASE_URL = "https://api.github.com";

    private static final Pattern GITHUB_OR_GITEA_UI_PR_PATH =
            Pattern.compile("^/([^/]+)/([^/]+)/(?:pull|pulls)/(\\d+)$");
    private static final Pattern API_PR_PATH =
            Pattern.compile("^/(?:api/v1/)?repos/([^/]+)/([^/]+)/pulls/(\\d+)$");

    public String normalizeScmProvider(String rawProvider) {
        if (rawProvider == null || rawProvider.isBlank()) {
            return SCM_PROVIDER_GITHUB;
        }
        String normalized = rawProvider.trim().toLowerCase(Locale.ROOT);
        if (SCM_PROVIDER_GITEA.equals(normalized)) {
            return SCM_PROVIDER_GITEA;
        }
        return SCM_PROVIDER_GITHUB;
    }

    public String normalizeScmApiBaseUrl(String provider, String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            if (SCM_PROVIDER_GITHUB.equals(provider)) {
                return DEFAULT_GITHUB_API_BASE_URL;
            }
            return "";
        }
        String normalized = rawBaseUrl.trim();
        return normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    public RepoCoordinates parseRepoCoordinates(String repoUrl) {
        if (repoUrl == null || repoUrl.isBlank()) {
            throw new ValidationException("catalog_repo_url is required");
        }
        String trimmed = repoUrl.trim();
        String path;
        if (trimmed.startsWith("git@")) {
            int separatorIndex = trimmed.indexOf(':');
            if (separatorIndex < 0 || separatorIndex + 1 >= trimmed.length()) {
                throw new ValidationException("Repository URL must include owner/repo: " + repoUrl);
            }
            path = trimmed.substring(separatorIndex + 1);
        } else {
            try {
                URI parsed = URI.create(trimmed);
                path = parsed.getPath();
                if (path.startsWith("/")) {
                    path = path.substring(1);
                }
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("Invalid repository URL: " + repoUrl);
            }
        }
        if (path.endsWith(".git")) {
            path = path.substring(0, path.length() - 4);
        }
        String[] parts = path.split("/");
        if (parts.length < 2) {
            throw new ValidationException("Repository URL must include owner/repo: " + repoUrl);
        }
        return new RepoCoordinates(parts[0], parts[1]);
    }

    public PrResult createPullRequest(
            String repoUrl,
            String defaultBranch,
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
            String branchName,
            String canonicalName
    ) {
        return createOrFindPullRequest(
                repoUrl,
                defaultBranch,
                scmProvider,
                scmApiBaseUrl,
                scmApiToken,
                branchName,
                "Publish " + canonicalName,
                "Automated publication from SDLC"
        );
    }

    public PrResult createOrFindPullRequest(
            String repoUrl,
            String defaultBranch,
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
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
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(scmApiBaseUrl + "/repos/" + repo.owner() + "/" + repo.repo() + "/pulls"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json");
            if (SCM_PROVIDER_GITEA.equals(scmProvider)) {
                requestBuilder.header("Accept", "application/json");
                requestBuilder.header("Authorization", "token " + scmApiToken);
            } else {
                requestBuilder.header("Accept", "application/vnd.github+json");
                requestBuilder.header("Authorization", "Bearer " + scmApiToken);
                requestBuilder.header("X-GitHub-Api-Version", "2022-11-28");
            }
            HttpRequest request = requestBuilder
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return parsePrResult(response.body());
            }
            if (response.statusCode() == 422 || response.statusCode() == 409) {
                Optional<PrResult> existingPr = findExistingPullRequest(
                        repo,
                        defaultBranch,
                        branchName,
                        scmApiToken,
                        scmProvider,
                        scmApiBaseUrl
                );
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

    public PrState fetchPrState(
            PrCoordinates pr,
            String token,
            String provider,
            String apiBaseUrl
    ) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(apiBaseUrl + "/repos/" + pr.owner() + "/" + pr.repo() + "/pulls/" + pr.number()))
                .GET();
        if (SCM_PROVIDER_GITEA.equals(provider)) {
            builder.header("Accept", "application/json");
        } else {
            builder.header("Accept", "application/vnd.github+json");
            builder.header("X-GitHub-Api-Version", "2022-11-28");
        }
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", SCM_PROVIDER_GITEA.equals(provider) ? "token " + token : "Bearer " + token);
        }
        HttpResponse<String> response = HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            log.warn("PR poll failed (HTTP {}): {}", response.statusCode(), TextUtil.truncate(response.body(), 500));
            return null;
        }
        Map<?, ?> parsed = JSON.readValue(response.body(), Map.class);
        boolean merged = Boolean.TRUE.equals(parsed.get("merged"));
        Object stateRaw = parsed.get("state");
        String state = stateRaw == null ? "" : String.valueOf(stateRaw);
        String mergeCommitSha = parsed.get("merge_commit_sha") == null ? null : String.valueOf(parsed.get("merge_commit_sha"));
        return new PrState(merged, "closed".equalsIgnoreCase(state), mergeCommitSha);
    }

    public PrCoordinates parsePrUrl(String prUrl) {
        try {
            URI uri = URI.create(prUrl.trim());
            String path = uri.getPath() == null ? "" : uri.getPath().trim();
            Matcher apiMatcher = API_PR_PATH.matcher(path);
            if (apiMatcher.matches()) {
                return new PrCoordinates(
                        apiMatcher.group(1),
                        apiMatcher.group(2),
                        Integer.parseInt(apiMatcher.group(3))
                );
            }
            Matcher uiMatcher = GITHUB_OR_GITEA_UI_PR_PATH.matcher(path);
            if (uiMatcher.matches()) {
                return new PrCoordinates(
                        uiMatcher.group(1),
                        uiMatcher.group(2),
                        Integer.parseInt(uiMatcher.group(3))
                );
            }
            return null;
        } catch (Exception ex) {
            log.warn("Cannot parse pr_url '{}': {}", prUrl, ex.getMessage());
            return null;
        }
    }

    private Optional<PrResult> findExistingPullRequest(
            RepoCoordinates repo,
            String targetBranch,
            String workBranch,
            String token,
            String provider,
            String apiBaseUrl
    ) {
        try {
            if (SCM_PROVIDER_GITEA.equals(provider)) {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(
                                apiBaseUrl
                                        + "/repos/"
                                        + repo.owner()
                                        + "/"
                                        + repo.repo()
                                        + "/pulls/"
                                        + urlEncode(targetBranch)
                                        + "/"
                                        + urlEncode(workBranch)
                        ))
                        .timeout(Duration.ofSeconds(30))
                        .header("Accept", "application/json")
                        .header("Authorization", "token " + token)
                        .GET()
                        .build();
                HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    return Optional.empty();
                }
                return Optional.of(parsePrResult(response.body()));
            }

            String head = repo.owner() + ":" + workBranch;
            String query = "state=open&head=" + urlEncode(head) + "&base=" + urlEncode(targetBranch);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiBaseUrl + "/repos/" + repo.owner() + "/" + repo.repo() + "/pulls?" + query))
                    .timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer " + token)
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .GET()
                    .build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return Optional.empty();
            }
            List<?> list = JSON.readValue(response.body(), List.class);
            if (list == null || list.isEmpty() || !(list.getFirst() instanceof Map<?, ?> first)) {
                return Optional.empty();
            }
            Object url = first.get("html_url");
            Object number = first.get("number");
            return Optional.of(new PrResult(
                    url == null ? null : String.valueOf(url),
                    number instanceof Number n ? n.intValue() : null
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private PrResult parsePrResult(String body) throws IOException {
        Map<?, ?> parsed = JSON.readValue(body, Map.class);
        Object prUrl = parsed.get("html_url");
        if (prUrl == null) {
            prUrl = parsed.get("url");
        }
        Object number = parsed.get("number");
        return new PrResult(prUrl == null ? null : String.valueOf(prUrl), number instanceof Number n ? n.intValue() : null);
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    public record RepoCoordinates(String owner, String repo) {}

    public record PrResult(String url, Integer number) {}

    public record PrCoordinates(String owner, String repo, int number) {}

    public record PrState(boolean merged, boolean closed, String mergeCommitSha) {}
}
