package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.RepoCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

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

import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.samePullRequestRepository;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.JSON;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.parseRepoCoordinates;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.nestedStringValue;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.stringValue;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.transportFailure;

@Component
@ConditionalOnProperty(prefix = "scm.providers.bitbucket-cloud", name = "enabled", havingValue = "true", matchIfMissing = false)
public class BitbucketCloudScmApiClient implements ScmApiClient {

    private static final String SCM_PROVIDER = "bitbucket-cloud";
    private static final String DISPLAY_NAME = "Bitbucket Cloud";

    private final Pattern uiPrPath;
    private final Pattern apiPrPath;
    private final String defaultApiBaseUrl;
    private final boolean defaultProvider;
    private final Duration requestTimeout;

    public BitbucketCloudScmApiClient(ScmProviderProperties scmProviderProperties) {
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
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(scmApiBaseUrl + "/repositories/" + repo.owner() + "/" + repo.repo() + "/pullrequests"))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + scmApiToken)
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(bitbucketCloudPullRequestPayload(defaultBranch, branchName, title, body))))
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
                .uri(URI.create(apiBaseUrl + "/repositories/" + pr.owner() + "/" + pr.repo() + "/pullrequests/" + pr.number()))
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
            String apiBaseUrl,
            boolean requireSameRepository
    ) {
        try {
            PrResult match = null;
            URI next = URI.create(apiBaseUrl + "/repositories/" + repo.owner() + "/" + repo.repo() + "/pullrequests?state=" + (requireSameRepository ? "OPEN&state=MERGED&state=DECLINED&state=SUPERSEDED" : "OPEN") + "&pagelen=100");
            var visited = new java.util.HashSet<URI>();
            URI origin = URI.create(apiBaseUrl);
            while (next != null) {
                if (!visited.add(next) || !java.util.Objects.equals(origin.getScheme(), next.getScheme())
                        || !java.util.Objects.equals(origin.getRawAuthority(), next.getRawAuthority())
                        || next.getUserInfo() != null || next.getFragment() != null) {
                    throw new IOException("Invalid pull request pagination URL");
                }
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(next)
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
                if (requireSameRepository && !(valuesRaw instanceof List<?>)) throw new IOException("Invalid PR lookup response");
                if (valuesRaw instanceof List<?> values) {
                    for (Object value : values) {
                        if (!(value instanceof Map<?, ?> candidate)) {
                            continue;
                        }
                        if (matchesBitbucketCloudPullRequest(candidate, targetBranch, workBranch)
                                && (!requireSameRepository || samePullRequestRepository(candidate.get("source"), candidate.get("destination"), "repository", "uuid"))) {
                            if (!requireSameRepository) return Optional.of(parsePrResult(candidate));
                            if (match != null) throw new IOException("Multiple matching pull requests");
                            match = parsePrResult(candidate);
                        }
                    }
                }
                Object nextRaw = parsed.get("next");
                if (nextRaw instanceof String nextUrl && !nextUrl.isBlank()) {
                    next = URI.create(nextUrl);
                } else {
                    next = null;
                }
            }
            return Optional.ofNullable(match);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            if (requireSameRepository) throw new ru.hgd.sdlc.domain.shared.ConflictException("SCM pull request lookup could not be confirmed");
            return Optional.empty();
        }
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

    private Map<String, Object> bitbucketCloudPullRequestPayload(
            String defaultBranch,
            String branchName,
            String title,
            String body
    ) {
        return Map.of(
                "title", title,
                "description", body,
                "source", Map.of(
                        "branch", Map.of("name", branchName)
                ),
                "destination", Map.of(
                        "branch", Map.of("name", defaultBranch)
                )
        );
    }

    private boolean matchesBitbucketCloudPullRequest(Map<?, ?> candidate, String targetBranch, String workBranch) {
        Object sourceRaw = candidate.get("source");
        Object destinationRaw = candidate.get("destination");
        if (!(sourceRaw instanceof Map<?, ?> source) || !(destinationRaw instanceof Map<?, ?> destination)) {
            return false;
        }
        Object sourceBranchRaw = source.get("branch");
        Object destinationBranchRaw = destination.get("branch");
        if (!(sourceBranchRaw instanceof Map<?, ?> sourceBranch) || !(destinationBranchRaw instanceof Map<?, ?> destinationBranch)) {
            return false;
        }
        return stringValue(sourceBranch.get("name")).equals(workBranch)
                && stringValue(destinationBranch.get("name")).equals(targetBranch);
    }

    private PrState parsePrState(String body) throws IOException {
        Map<?, ?> parsed = JSON.readValue(body, Map.class);
        String state = stringValue(parsed.get("state"));
        boolean merged = Boolean.TRUE.equals(parsed.get("merged")) || "MERGED".equalsIgnoreCase(state);
        boolean closed = Boolean.TRUE.equals(parsed.get("closed"))
                || merged
                || "DECLINED".equalsIgnoreCase(state);
        String mergeCommitSha = null;
        Object mergeCommit = parsed.get("merge_commit");
        if (mergeCommit instanceof Map<?, ?> mergeCommitMap) {
            mergeCommitSha = stringValue(mergeCommitMap.get("hash"));
        }
        if (mergeCommitSha == null || mergeCommitSha.isBlank()) {
            Object mergeCommitRaw = parsed.get("mergeCommit");
            if (mergeCommitRaw != null && !(mergeCommitRaw instanceof Map<?, ?>)) {
                mergeCommitSha = stringValue(mergeCommitRaw);
            }
        }
        return new PrState(merged, closed, mergeCommitSha,
                nestedStringValue(parsed, "source", "branch", "name"), nestedStringValue(parsed, "destination", "branch", "name"), nestedStringValue(parsed, "source", "commit", "hash"));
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
