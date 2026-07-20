package ru.hgd.sdlc.application.publication;

import org.apache.hc.core5.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.RepoCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.JSON;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.parseRepoCoordinates;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.stringValue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class SourceControlScmApiClient implements ScmApiClient {

    private static final String SCM_PROVIDER = "source-control";
    private static final String DISPLAY_NAME = "Source Control";
    private static final String SC_API_PATH = "/sc/api/v3";
    private static final String REPOS_PATH = "/repos/";
    private static final String PULLS_PATH = "/pulls";
    private static final String API_HOST_PREFIX = "api.";
    private static final String PR_CREATION_FAILED_PREFIX = "PR creation failed: ";
    private static final String DEFAULT_TENANT_ID = "167df516-b484-48d5-ac64-d8645d456db9";
    private static final Map<String, String> TENANTS_BY_HOST = Map.of(
        "sc-ci.sber.ru", DEFAULT_TENANT_ID,
        "sc-cd.sber.ru", "e9a9e2bf-2b75-403e-aaa3-14175864dc43",
        "sc-ci-gs.sberbank.ru", "1bf865d5-535e-444b-819b-6dce215e8770",
        "sc-ci-ift.sigma.sbrf.ru", "834c8e52-0834-4c14-91bb-f6bbfa1400ef",
        "sc-cd-ift.sigma.sbrf.ru", "4ceb3f9d-f35c-435b-83d3-ab9f51bb65ca"
    );

    private final Pattern uiPrPath;
    private final Pattern apiPrPath;
    private final String defaultApiBaseUrl;
    private final boolean defaultProvider;

    public SourceControlScmApiClient(ScmProviderProperties scmProviderProperties) {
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
                matcher.group("owner"),
                matcher.group("repo"),
                Integer.parseInt(matcher.group("number"))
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
        String apiBaseUrl = resolveApiBaseUrl(scmApiBaseUrl);
        String tenantId = resolveTenantId(apiBaseUrl);
        try {
            validatePullRequest(defaultBranch, branchName, title, body);
            Map<String, Object> payload = pullRequestPayload(defaultBranch, branchName, title, body);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiBaseUrl + SC_API_PATH + REPOS_PATH + tenantId + "/" + repo.owner() + "/" + repo.repo() + PULLS_PATH))
                    .timeout(Duration.ofSeconds(30))
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + scmApiToken)
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return parsePrResult(
                        response.body(),
                        response.headers().firstValue(HttpHeaders.LOCATION).orElse(null),
                        apiBaseUrl
                );
            }
            throw new ValidationException(PR_CREATION_FAILED_PREFIX + "HTTP " + response.statusCode() + " " + TextUtil.truncate(response.body(), 1000));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ValidationException(PR_CREATION_FAILED_PREFIX + ex.getMessage());
        } catch (IOException ex) {
            throw new ValidationException(PR_CREATION_FAILED_PREFIX + ex.getMessage());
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
        String tenantId = resolveTenantId(resolvedApiBaseUrl);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(resolvedApiBaseUrl + SC_API_PATH + REPOS_PATH + tenantId + "/" + pr.owner() + "/" + pr.repo() + PULLS_PATH + "/" + pr.number()))
                .GET()
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
        if (token != null && !token.isBlank()) {
            builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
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
        boolean merged = "merged".equalsIgnoreCase(state);
        boolean closed = merged || "closed".equalsIgnoreCase(state);
        String mergeCommitSha = stringValue(parsed.get("merge_commit_sha"));
        return new PrState(merged, closed, mergeCommitSha.isBlank() ? null : mergeCommitSha);
    }

    private PrResult parsePrResult(String body, String location, String apiBaseUrl) throws IOException {
        Map<?, ?> parsed = JSON.readValue(body, Map.class);
        Object prUrl = parsed.get("html_url");
        if (prUrl == null) {
            prUrl = parsed.get("url");
        }
        Object index = parsed.get("index");
        String resolvedLocation = resolveLocation(apiBaseUrl, location);
        Integer prIndex = index instanceof Number number ? number.intValue() : pullRequestIndex(resolvedLocation);
        return new PrResult(prUrl == null ? resolvedLocation : String.valueOf(prUrl), prIndex);
    }

    private void validatePullRequest(String base, String head, String title, String body) {
        validateRequiredField("title", title, 100);
        validateRequiredField("head", head, 100);
        validateRequiredField("base", base, 100);
        if (body != null && body.length() > 512) {
            throw new ValidationException("body must not exceed 512 characters");
        }
    }

    private void validateRequiredField(String field, String value, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new ValidationException(field + " is required");
        }
        if (value.length() > maxLength) {
            throw new ValidationException(field + " must not exceed " + maxLength + " characters");
        }
    }

    private String resolveLocation(String apiBaseUrl, String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        URI locationUri = URI.create(location.trim());
        if (locationUri.isAbsolute()) {
            return locationUri.toString();
        }
        String path = locationUri.getPath();
        if (path != null && path.startsWith(SC_API_PATH + "/")) {
            return apiBaseUrl + path;
        }
        String relativePath = path != null && path.startsWith("/") ? path.substring(1) : path;
        return apiBaseUrl + SC_API_PATH + "/" + relativePath;
    }

    private Integer pullRequestIndex(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        String path = URI.create(location).getPath();
        int separator = path == null ? -1 : path.lastIndexOf('/');
        if (separator < 0 || separator + 1 >= path.length()) {
            return null;
        }
        try {
            return Integer.valueOf(path.substring(separator + 1));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private Map<String, Object> pullRequestPayload(String defaultBranch, String branchName, String title, String body) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", title);
        payload.put("head", branchName);
        payload.put("base", defaultBranch);
        if (body != null && !body.isBlank()) {
            payload.put("body", body);
        }
        return payload;
    }

    private String resolveApiBaseUrl(String apiBaseUrl) {
        String normalized = apiBaseUrl == null ? "" : apiBaseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.endsWith(SC_API_PATH)) {
            return normalized.substring(0, normalized.length() - SC_API_PATH.length());
        }
        return normalized;
    }

    String resolveTenantId(String apiBaseUrl) {
        try {
            URI uri = URI.create(apiBaseUrl);
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return DEFAULT_TENANT_ID;
            }
            String normalizedHost = host.trim().toLowerCase(java.util.Locale.ROOT);
            if (normalizedHost.startsWith(API_HOST_PREFIX)) {
                normalizedHost = normalizedHost.substring(API_HOST_PREFIX.length());
            }
            return TENANTS_BY_HOST.getOrDefault(normalizedHost, DEFAULT_TENANT_ID);
        } catch (IllegalArgumentException ex) {
            return DEFAULT_TENANT_ID;
        }
    }
}
