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
@ConditionalOnProperty(prefix = "scm.providers.bitbucket", name = "enabled", havingValue = "true", matchIfMissing = false)
public class BitbucketScmApiClient implements ScmApiClient {

    private static final String SCM_PROVIDER = "bitbucket";
    private static final String DISPLAY_NAME = "Bitbucket Server";

    private final Pattern uiPrPath;
    private final Pattern apiPrPath;
    private final String defaultApiBaseUrl;
    private final boolean defaultProvider;
    private final Duration requestTimeout;

    public BitbucketScmApiClient(ScmProviderProperties scmProviderProperties) {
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
        String owner = matcher.group(1);
        if (path.startsWith("/users/") && !owner.startsWith("~")) {
            owner = "~" + owner;
        }
        return new PrCoordinates(
                owner,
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
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(scmApiBaseUrl + "/rest/api/1.0/projects/" + repo.owner() + "/repos/" + repo.repo() + "/pull-requests"))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + scmApiToken)
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(bitbucketPullRequestPayload(repo, defaultBranch, branchName, title, body))))
                    .build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return parsePrResult(response.body());
            }
            if (response.statusCode() == 409) {
                Optional<PrResult> existingPr = findExistingPullRequest(repo, defaultBranch, branchName, scmApiToken, gitUsername, scmApiBaseUrl, false);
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
        return findExistingPullRequest(parseRepoCoordinates(repoUrl), targetBranch, sourceBranch, token, gitUsername, apiBaseUrl, true);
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
                .uri(URI.create(apiBaseUrl + "/rest/api/1.0/projects/" + pr.owner() + "/repos/" + pr.repo() + "/pull-requests/" + pr.number()))
                .GET()
                .header("Accept", "application/json");
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return null;
        }
        return parsePrState(response.body());
    }

    private Optional<PrResult> findExistingPullRequest(
            RepoCoordinates repo,
            String targetBranch,
            String workBranch,
            String token,
            String gitUsername,
            String apiBaseUrl,
            boolean requireSameRepository
    ) {
        try {
            PrResult match = null;
            int start = 0;
            while (true) {
                String query = "state=" + (requireSameRepository ? "ALL&direction=INCOMING&at=" : "OPEN&direction=OUTGOING&at=") + urlEncode(branchRef(targetBranch)) + "&limit=100&start=" + start;
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(apiBaseUrl + "/rest/api/1.0/projects/" + repo.owner() + "/repos/" + repo.repo() + "/pull-requests?" + query))
                        .timeout(requestTimeout)
                        .header("Accept", "application/json")
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build();
                HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new IOException("SCM pull request lookup failed");
                }
                Map<?, ?> parsed = JSON.readValue(response.body(), Map.class);
                Object valuesRaw = parsed.get("values");
                if (requireSameRepository && !(valuesRaw instanceof java.util.List<?>)) throw new IOException("Invalid PR lookup response");
                if (valuesRaw instanceof java.util.List<?> values) {
                    for (Object value : values) {
                        if (!(value instanceof Map<?, ?> candidate)) {
                            continue;
                        }
                        if (matchesBitbucketPullRequest(candidate, targetBranch, workBranch)
                                && (!requireSameRepository || samePullRequestRepository(candidate.get("fromRef"), candidate.get("toRef"), "repository", "id"))) {
                            if (!requireSameRepository) return Optional.of(parsePrResult(candidate));
                            if (match != null) throw new IOException("Multiple matching pull requests");
                            match = parsePrResult(candidate);
                        }
                    }
                }
                if (Boolean.TRUE.equals(parsed.get("isLastPage"))) {
                    return Optional.ofNullable(match);
                }
                Object nextPageStart = parsed.get("nextPageStart");
                if (nextPageStart instanceof Number n && n.intValue() > start) {
                    start = n.intValue();
                } else {
                    throw new IOException("Incomplete PR lookup");
                }
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            if (requireSameRepository) throw new ru.hgd.sdlc.domain.shared.ConflictException("SCM pull request lookup could not be confirmed");
            return Optional.empty();
        }
    }

    PrState parsePrState(String body) throws IOException {
        Map<?, ?> parsed = JSON.readValue(body, Map.class);
        String state = stringValue(parsed.get("state"));
        boolean merged = Boolean.TRUE.equals(parsed.get("merged")) || "MERGED".equalsIgnoreCase(state);
        boolean closed = Boolean.TRUE.equals(parsed.get("closed"))
                || merged
                || "DECLINED".equalsIgnoreCase(state);
        String mergeCommitSha = null;
        Object properties = parsed.get("properties");
        if (properties instanceof Map<?, ?> propertyMap) {
            mergeCommitSha = stringValue(propertyMap.get("mergeCommit"));
        }
        return new PrState(merged, closed, mergeCommitSha,
                nestedStringValue(parsed, "fromRef", "displayId"), nestedStringValue(parsed, "toRef", "displayId"), nestedStringValue(parsed, "fromRef", "latestCommit"));
    }

    private PrResult parsePrResult(String body) throws IOException {
        Map<?, ?> parsed = JSON.readValue(body, Map.class);
        return parsePrResult(parsed);
    }

    private PrResult parsePrResult(Map<?, ?> parsed) {
        Object prUrl = extractBitbucketPrUrl(parsed);
        Object number = parsed.get("id");
        if (!(number instanceof Number)) {
            number = parsed.get("number");
        }
        return new PrResult(prUrl == null ? null : String.valueOf(prUrl), number instanceof Number n ? n.intValue() : null);
    }

    private Map<String, Object> bitbucketPullRequestPayload(
            RepoCoordinates repo,
            String defaultBranch,
            String branchName,
            String title,
            String body
    ) {
        return Map.of(
                "title", title,
                "description", body,
                "fromRef", bitbucketRef(repo, branchName),
                "toRef", bitbucketRef(repo, defaultBranch)
        );
    }

    private Map<String, Object> bitbucketRef(RepoCoordinates repo, String branchName) {
        return Map.of(
                "id", branchRef(branchName),
                "repository", Map.of(
                        "slug", repo.repo(),
                        "project", Map.of("key", repo.owner())
                )
        );
    }

    private boolean matchesBitbucketPullRequest(Map<?, ?> candidate, String targetBranch, String workBranch) {
        Object fromRef = candidate.get("fromRef");
        Object toRef = candidate.get("toRef");
        if (!(fromRef instanceof Map<?, ?> fromRefMap) || !(toRef instanceof Map<?, ?> toRefMap)) {
            return false;
        }
        return branchRef(workBranch).equals(stringValue(fromRefMap.get("id")))
                && branchRef(targetBranch).equals(stringValue(toRefMap.get("id")));
    }

    private Object extractBitbucketPrUrl(Map<?, ?> parsed) {
        Object linksRaw = parsed.get("links");
        if (linksRaw instanceof Map<?, ?> links) {
            Object html = extractFirstLinkHref(links.get("html"));
            if (html != null) {
                return html;
            }
            Object self = extractFirstLinkHref(links.get("self"));
            if (self != null) {
                return self;
            }
        }
        Object url = parsed.get("url");
        return url == null ? null : url;
    }

    private Object extractFirstLinkHref(Object raw) {
        if (raw instanceof java.util.List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> first) {
            Object href = first.get("href");
            if (href != null) {
                return href;
            }
        }
        if (raw instanceof Map<?, ?> map) {
            Object href = map.get("href");
            if (href != null) {
                return href;
            }
        }
        return null;
    }
}
