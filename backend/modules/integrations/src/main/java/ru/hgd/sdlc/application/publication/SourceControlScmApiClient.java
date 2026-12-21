package ru.hgd.sdlc.application.publication;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.RepoCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.PR_CREATION_FAILED;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.JSON;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.parseRepoCoordinates;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.nestedStringValue;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.stringValue;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.urlEncode;

import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.transportFailure;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@ConditionalOnProperty(prefix = "scm.providers.source-control", name = "enabled", havingValue = "true", matchIfMissing = false)
public class SourceControlScmApiClient implements ScmApiClient {

    private static final String SCM_PROVIDER = "source-control";
    private static final String DISPLAY_NAME = "Source Control";
    private static final String SC_API_PATH = "/sc/api/v3";
    private static final String REPOS_PATH = "/repos/";
    private static final String PULLS_PATH = "/pulls";
    private static final String API_HOST_PREFIX = "api.";
    private static final String PR_CREATION_FAILED_PREFIX = PR_CREATION_FAILED;
    private static final String INVALID_API_URL = "scm_api_base_url must be an absolute HTTP(S) URL with a valid host,"
            + " a port from 1 to 65535 if specified, and no query or fragment";
    private static final Pattern TENANT_ID_PATTERN = Pattern.compile("[A-Za-z0-9._~-]+");

    private final Pattern uiPrPath;
    private final Pattern apiPrPath;
    private final String defaultApiBaseUrl;
    private final boolean defaultProvider;
    private final Duration requestTimeout;
    private final String defaultTenantId;
    private final Map<String, String> tenantsByHost;

    public SourceControlScmApiClient(ScmProviderProperties scmProviderProperties) {
        this.requestTimeout = scmProviderProperties.getRequestTimeout();
        ScmProviderProperties.Provider config = scmProviderProperties.requireProvider(SCM_PROVIDER);
        this.uiPrPath = config.uiPrPathPattern();
        this.apiPrPath = config.apiPrPathPattern();
        this.defaultApiBaseUrl = config.getDefaultApiBaseUrl();
        this.defaultProvider = config.isDefaultProvider();
        this.defaultTenantId = normalizeTenantId(config.getDefaultTenantId(), "default-tenant-id", true);
        this.tenantsByHost = normalizeTenantsByHost(config.getTenantsByHost());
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
                    .timeout(requestTimeout)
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
            throw new ValidationException(PR_CREATION_FAILED_PREFIX + transportFailure(ex));
        } catch (IOException ex) {
            throw new ValidationException(PR_CREATION_FAILED_PREFIX + transportFailure(ex));
        }
    }

    @Override
    public Optional<PrResult> findExistingPullRequest(String repoUrl, String targetBranch, String provider,
                                                       String apiBaseUrl, String token, String gitUsername,
                                                       String sourceBranch) throws InterruptedException {
        RepoCoordinates repo = parseRepoCoordinates(repoUrl);
        String base = resolveApiBaseUrl(apiBaseUrl);
        String endpoint = base + SC_API_PATH + REPOS_PATH + resolveTenantId(base) + "/" + repo.owner() + "/" + repo.repo() + PULLS_PATH;
        try {
            PrResult match = null;
            for (int page = 1; page <= 100; page++) {
                String query = "state=all&head=" + urlEncode(sourceBranch) + "&base=" + urlEncode(targetBranch)
                        + "&per_page=100&page=" + page;
                HttpRequest request = HttpRequest.newBuilder().uri(URI.create(endpoint + "?" + query))
                        .timeout(requestTimeout).header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).GET().build();
                HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() < 200 || response.statusCode() >= 300) throw new IOException("Pull request lookup failed");
                List<?> candidates = JSON.readValue(response.body(), List.class);
                if (candidates == null) throw new IOException("Invalid PR lookup response");
                for (Object value : candidates) {
                    if (!(value instanceof Map<?, ?> candidate)) throw new IOException("Invalid PR lookup receipt");
                    String head = nestedStringValue(candidate, "head", "ref");
                    String target = nestedStringValue(candidate, "base", "ref");
                    if (head == null || target == null) throw new IOException("Incomplete PR lookup receipt");
                    if (!sourceBranch.equals(head) || !targetBranch.equals(target)) continue;
                    String repository = nestedStringValue(candidate, "head", "repo", "full_name");
                    if (repository == null) throw new IOException("PR source repository could not be verified");
                    if (!(repo.owner() + "/" + repo.repo()).equalsIgnoreCase(repository)) continue;
                    if (match != null) throw new IOException("Multiple matching pull requests");
                    match = parsePrResult(JSON.writeValueAsString(candidate), null, base);
                    if (match.url() == null || match.number() == null) throw new IOException("Incomplete PR lookup receipt");
                }
                if (candidates.size() < 100) return Optional.ofNullable(match);
            }
            throw new IOException("Pull request lookup was incomplete");
        } catch (IOException ex) {
            throw new ru.hgd.sdlc.domain.shared.ConflictException("SCM pull request lookup could not be confirmed");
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
                .timeout(requestTimeout)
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
        return new PrState(merged, closed, mergeCommitSha.isBlank() ? null : mergeCommitSha,
                nestedStringValue(parsed, "head", "ref"), nestedStringValue(parsed, "base", "ref"), nestedStringValue(parsed, "head", "sha"));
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
        URI uri;
        try {
            uri = URI.create(apiBaseUrl == null ? "" : apiBaseUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(INVALID_API_URL);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()
                || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getPort() == 0 || uri.getPort() > 65535
                || uri.getRawAuthority().endsWith(":")
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new ValidationException(INVALID_API_URL);
        }
        String host = normalizeHost(uri.getHost());
        String tenantId = tenantsByHost.get(host);
        if (tenantId != null) {
            return tenantId;
        }
        if (!defaultTenantId.isBlank()) {
            return defaultTenantId;
        }
        throw new ValidationException("No Source Control tenant configured for host " + host
                + "; configure scm.providers.source-control.tenants-by-host or an explicit default-tenant-id");
    }

    private Map<String, String> normalizeTenantsByHost(Map<String, String> configuredTenants) {
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : configuredTenants.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()
                    || entry.getValue() == null || entry.getValue().isBlank()) {
                throw new ValidationException("scm.providers.source-control.tenants-by-host requires nonblank hosts and tenant IDs");
            }
            String host = normalizeHost(entry.getKey());
            String tenant = normalizeTenantId(entry.getValue(), "tenants-by-host", false);
            String previous = normalized.putIfAbsent(host, tenant);
            if (previous != null && !previous.equals(tenant)) {
                throw new ValidationException("Conflicting Source Control tenants configured for host " + host);
            }
        }
        return Map.copyOf(normalized);
    }

    private String normalizeTenantId(String value, String property, boolean optional) {
        String tenantId = value == null ? "" : value.trim();
        if (optional && tenantId.isEmpty()) {
            return "";
        }
        if (!TENANT_ID_PATTERN.matcher(tenantId).matches() || ".".equals(tenantId) || "..".equals(tenantId)) {
            throw new ValidationException("scm.providers.source-control." + property
                    + " requires tenant IDs containing only letters, digits, '.', '_', '~' or '-'; '.' and '..' are not allowed");
        }
        return tenantId;
    }

    private String normalizeHost(String host) {
        String normalized = host.trim().toLowerCase(java.util.Locale.ROOT);
        return normalized.startsWith(API_HOST_PREFIX) ? normalized.substring(API_HOST_PREFIX.length()) : normalized;
    }
}
