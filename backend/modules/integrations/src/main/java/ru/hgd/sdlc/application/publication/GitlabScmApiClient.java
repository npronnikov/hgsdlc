package ru.hgd.sdlc.application.publication;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.JSON;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.nestedStringValue;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.stringValue;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.transportFailure;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.urlEncode;

@Component
@ConditionalOnProperty(prefix = "scm.providers.gitlab", name = "enabled", havingValue = "true", matchIfMissing = false)
public class GitlabScmApiClient implements ScmApiClient {
    private static final String SCM_PROVIDER = "gitlab";

    private final Pattern uiPrPath;
    private final Pattern apiPrPath;
    private final String defaultApiBaseUrl;
    private final boolean defaultProvider;
    private final Duration requestTimeout;

    public GitlabScmApiClient(ScmProviderProperties properties) {
        this.requestTimeout = properties.getRequestTimeout();
        ScmProviderProperties.Provider config = properties.requireProvider(SCM_PROVIDER);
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
        return "GitLab";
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
        Matcher uiMatcher = uiPrPath.matcher(path);
        if (uiMatcher.matches()) {
            matcher = uiMatcher;
        }
        // The router has already decoded the URI path, including an encoded project namespace.
        String project = matcher.group("project");
        int separator = project.lastIndexOf('/');
        return new PrCoordinates(separator < 0 ? "" : project.substring(0, separator),
                project.substring(separator + 1), Integer.parseInt(matcher.group("number")));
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
        String endpoint = mergeRequestsUrl(scmApiBaseUrl, projectPath(repoUrl, scmApiBaseUrl));
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("source_branch", branchName);
            payload.put("target_branch", defaultBranch);
            payload.put("title", title);
            if (body != null && !body.isBlank()) {
                payload.put("description", body);
            }
            GitlabHttpClient http = new GitlabHttpClient(apiUrl(scmApiBaseUrl), scmApiToken, requestTimeout);
            GitlabHttpClient.Response response = http.post(endpoint, JSON.writeValueAsString(payload));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return parseResult(JSON.readValue(response.body(), Map.class));
            }
            if (response.statusCode() == 409) {
                Optional<PrResult> existing = findExistingMergeRequest(http, response.uri().toString(), defaultBranch, branchName, false);
                if (existing.isPresent()) {
                    return existing.get();
                }
            }
            throw new ValidationException("PR creation failed: HTTP " + response.statusCode() + " "
                    + TextUtil.truncate(response.body(), 1000));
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
                                                     String sourceBranch) throws InterruptedException {
        String endpoint = mergeRequestsUrl(apiBaseUrl, projectPath(repoUrl, apiBaseUrl));
        var http = new GitlabHttpClient(apiUrl(apiBaseUrl), token, requestTimeout);
        return findExistingMergeRequest(http, endpoint, targetBranch, sourceBranch, true);
    }

    @Override
    public PrState fetchPrState(
            PrCoordinates pr,
            String token,
            String provider,
            String apiBaseUrl,
            String gitUsername
    ) throws IOException, InterruptedException {
        // An empty owner represents a numeric project ID from an API URL.
        String project = pr.owner().isEmpty() ? pr.repo() : pr.owner() + "/" + pr.repo();
        GitlabHttpClient http = new GitlabHttpClient(apiUrl(apiBaseUrl), token, requestTimeout);
        GitlabHttpClient.Response response = http.get(mergeRequestsUrl(apiBaseUrl, project) + "/" + pr.number());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return null;
        }
        Map<?, ?> parsed = JSON.readValue(response.body(), Map.class);
        PrState state = parsePrState(parsed);
        if (state.merged() && state.mergeCommitSha() == null) {
            String candidate = stringValue(parsed.get("sha"));
            String targetBranch = stringValue(parsed.get("target_branch"));
            if (!candidate.isBlank() && !targetBranch.isBlank()) {
                // A source head is authoritative for ordinary FF only if it reached the target history.
                // Automatic rebase / merge trains may have produced different commits.
                String resolvedMrUrl = response.uri().toString();
                String projectUrl = resolvedMrUrl.substring(0, resolvedMrUrl.lastIndexOf("/merge_requests/"));
                String query = "refs%5B%5D=" + urlEncode(candidate)
                        + "&refs%5B%5D=" + urlEncode("refs/heads/" + targetBranch);
                GitlabHttpClient.Response mergeBase = http.get(projectUrl + "/repository/merge_base?" + query);
                if (mergeBase.statusCode() == 200
                        && candidate.equals(stringValue(JSON.readValue(mergeBase.body(), Map.class).get("id")))) {
                    return new PrState(true, true, candidate, state.sourceBranch(), state.targetBranch(), state.sourceCommitSha());
                }
            }
        }
        return state;
    }

    PrState parsePrState(String body) throws IOException {
        return parsePrState(JSON.readValue(body, Map.class));
    }

    private PrState parsePrState(Map<?, ?> parsed) {
        String state = stringValue(parsed.get("state"));
        boolean merged = "merged".equalsIgnoreCase(state);
        boolean closed = merged || "closed".equalsIgnoreCase(state);
        String sha = stringValue(parsed.get("merge_commit_sha"));
        if (merged && sha.isBlank()) {
            sha = stringValue(parsed.get("squash_commit_sha"));
        }
        return new PrState(merged, closed, sha.isBlank() ? null : sha,
                nestedStringValue(parsed, "source_branch"), nestedStringValue(parsed, "target_branch"), nestedStringValue(parsed, "sha"));
    }

    private Optional<PrResult> findExistingMergeRequest(
            GitlabHttpClient http, String endpoint, String targetBranch, String sourceBranch, boolean recovery
    ) throws InterruptedException {
        String query = "state=" + (recovery ? "all" : "opened") + "&scope=all&source_branch=" + urlEncode(sourceBranch)
                + "&target_branch=" + urlEncode(targetBranch) + "&per_page=100";
        try {
            PrResult match = null;
            String url = endpoint + "?" + query;
            Set<String> visited = new HashSet<>();
            while (url != null && visited.add(url)) {
                GitlabHttpClient.Response response = http.get(url);
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new IOException("Pull request lookup failed");
                }
                List<?> results = JSON.readValue(response.body(), List.class);
                if (results == null && recovery) throw new IOException("Invalid PR lookup response");
                if (results == null || results.isEmpty()) {
                    return Optional.ofNullable(match);
                }
                for (Object result : results) {
                    // Incoming fork MRs may have identical branch names. Publication uses local branches.
                    if (recovery && (!(result instanceof Map<?, ?> candidate)
                            || !(candidate.get("source_project_id") instanceof Number)
                            || !(candidate.get("target_project_id") instanceof Number))) {
                        throw new IOException("Incomplete PR lookup receipt");
                    }
                    if (result instanceof Map<?, ?> mr
                            && mr.get("source_project_id") instanceof Number sourceId
                            && mr.get("target_project_id") instanceof Number targetId
                            && sourceId.longValue() == targetId.longValue()) {
                        if (!recovery) return Optional.of(parseResult(mr));
                        if (match != null) throw new IOException("Multiple matching pull requests");
                        match = parseResult(mr);
                    }
                }
                url = http.nextPage(response);
            }
            if (url != null) throw new IOException("Incomplete PR lookup");
            return Optional.ofNullable(match);
        } catch (IOException ex) {
            if (recovery) throw new ru.hgd.sdlc.domain.shared.ConflictException("SCM pull request lookup could not be confirmed");
            return Optional.empty();
        }
    }

    private PrResult parseResult(Map<?, ?> parsed) {
        Object url = parsed.get("web_url");
        Object iid = parsed.get("iid");
        return new PrResult(url == null ? null : String.valueOf(url), iid instanceof Number n ? n.intValue() : null);
    }

    private String mergeRequestsUrl(String apiBaseUrl, String project) {
        return apiUrl(apiBaseUrl) + "/projects/" + urlEncode(project).replace("+", "%20") + "/merge_requests";
    }

    private String apiUrl(String baseUrl) {
        return baseUrl.replaceAll("/+$", "") + "/api/v4";
    }

    private String stripInstallationPrefix(String path, String apiBaseUrl) {
        String prefix = URI.create(apiBaseUrl).getPath().replaceAll("/+$", "");
        if (!path.startsWith(prefix + "/")) {
            throw new IllegalArgumentException("GitLab URL does not start with the configured installation path");
        }
        return path.substring(prefix.length());
    }

    private String projectPath(String repoUrl, String apiBaseUrl) {
        if (repoUrl == null || repoUrl.isBlank()) {
            throw new ValidationException("Repository URL is required");
        }
        String value = repoUrl.trim();
        String path;
        if (value.startsWith("git@")) {
            int separator = value.indexOf(':');
            path = separator < 0 ? null : value.substring(separator + 1);
        } else {
            try {
                URI uri = URI.create(value);
                path = uri.getPath();
                if ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) {
                    path = stripInstallationPrefix(path, apiBaseUrl);
                }
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("Invalid repository URL: " + repoUrl);
            }
        }
        if (path != null) {
            path = path.replaceAll("^/+|/+$", "");
            if (path.endsWith(".git")) {
                path = path.substring(0, path.length() - 4);
            }
        }
        if (path == null || !path.matches("[^/]+(?:/[^/]+)+")) {
            throw new ValidationException("Repository URL must include namespace/project: " + repoUrl);
        }
        return path;
    }
}
