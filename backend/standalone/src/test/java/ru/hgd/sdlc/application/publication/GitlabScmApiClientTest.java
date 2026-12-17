package ru.hgd.sdlc.application.publication;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.JSON;

class GitlabScmApiClientTest {
    private static final String MR_JSON = """
            {"id":9001,"iid":42,"source_project_id":123,"target_project_id":123,
             "web_url":"https://gitlab.example.com/group/sub/catalog/-/merge_requests/42"}
            """;
    private GitlabScmApiClient client;
    private HttpServer server;
    private final List<RequestCapture> requests = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        client = new GitlabScmApiClient(ScmProviderTestProperties.create());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void exposesGitlabMetadata() {
        assertEquals("gitlab", client.provider());
        assertEquals("GitLab", client.displayName());
        assertFalse(client.isDefaultProvider());
        assertEquals("https://gitlab.com", client.defaultApiBaseUrl());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://gitlab.example.com/group/sub/catalog.git",
            "git@gitlab.example.com:group/sub/catalog.git",
            "ssh://git@gitlab.example.com:2222/group/sub/catalog.git",
            "https://gitlab.example.com/group/sub/catalog/",
            "https://gitlab.example.com/group%2Fsub/catalog.git"
    })
    void createsMergeRequestWithFullProjectPathAndProjectScopedIid(String repoUrl) throws Exception {
        respondWith(201, MR_JSON);

        PrResult result = create(repoUrl);

        assertEquals(new PrResult("https://gitlab.example.com/group/sub/catalog/-/merge_requests/42", 42), result);
        assertEquals(1, requests.size());
        RequestCapture request = requests.getFirst();
        assertEquals("POST", request.method());
        assertEquals("/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests", request.uri().getRawPath());
        assertEquals("secret", request.token());
        assertEquals("application/json", request.contentType());
        assertEquals("application/json", request.accept());
        assertEquals(Map.of("source_branch", "feature/a+b", "target_branch", "release/1",
                "title", "Publish Catalog", "description", "Publication body"), JSON.readValue(request.body(), Map.class));
    }

    @Test
    void preservesNamespaceNamedScm() {
        respondWith(201, MR_JSON);
        create("https://gitlab.example.com/scm/sub/catalog.git");
        assertEquals("/api/v4/projects/scm%2Fsub%2Fcatalog/merge_requests", requests.getFirst().uri().getRawPath());
    }

    @Test
    void optionalDescriptionMayBeAbsent() throws Exception {
        respondWith(201, MR_JSON);
        client.createOrFindPullRequest("https://gitlab.example.com/group/catalog.git", "main", "gitlab",
                baseUrl(), "secret", "bot", "feature", "Title", null);
        assertFalse(JSON.readValue(requests.getFirst().body(), Map.class).containsKey("description"));
    }

    @Test
    void reconciliationLooksUpTheSameProjectAndBranchesWithoutPosting() throws Exception {
        String fork = """
                {"iid":99,"source_project_id":456,"target_project_id":123,"web_url":"https://gitlab.example.com/fork"}
                """;
        respondWith(200, "[" + fork + "," + MR_JSON + "]");
        var router = new ScmApiClientRouter(List.of(client));

        var result = router.findExistingPullRequest("https://gitlab.example.com/group/sub/catalog.git",
                "release/1", "gitlab", baseUrl(), "secret", "bot", "feature/a+b");

        assertEquals(42, result.orElseThrow().number());
        assertEquals(1, requests.size());
        assertEquals("GET", requests.getFirst().method());
        assertEquals("state=all&scope=all&source_branch=feature%2Fa%2Bb&target_branch=release%2F1&per_page=100",
                requests.getFirst().uri().getRawQuery());
    }

    @Test
    void conflictFindsOpenedMergeRequestForBothBranches() {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            respond(exchange, "POST".equals(exchange.getRequestMethod()) ? 409 : 200,
                    "POST".equals(exchange.getRequestMethod()) ? "{\"message\":\"already exists\"}" : "[" + MR_JSON + "]");
        });
        server.start();

        assertEquals(42, create("https://gitlab.example.com/group/sub/catalog.git").number());
        assertEquals(2, requests.size());
        RequestCapture lookup = requests.get(1);
        assertEquals("GET", lookup.method());
        assertEquals("/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests", lookup.uri().getRawPath());
        assertEquals("state=opened&scope=all&source_branch=feature%2Fa%2Bb&target_branch=release%2F1&per_page=100",
                lookup.uri().getRawQuery());
        assertEquals("secret", lookup.token());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void conflictSkipsForkMergeRequestsIncludingAcrossPages(boolean paginated) {
        String fork = "{\"iid\":99,\"source_project_id\":456,\"target_project_id\":123,\"web_url\":\"https://gitlab.example.com/fork-mr\"}";
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if ("POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 409, "conflict");
            } else if (!paginated) {
                respond(exchange, 200, "[" + fork + "," + MR_JSON + "]");
            } else if (exchange.getRequestURI().getRawQuery().contains("&page=2")) {
                respond(exchange, 200, "[" + MR_JSON + "]");
            } else {
                exchange.getResponseHeaders().add("Link", "<" + baseUrl() + "/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests?" + exchange.getRequestURI().getRawQuery() + "&page=2>; rel=\"next\"");
                respond(exchange, 200, "[" + fork + "]");
            }
        });
        server.start();

        assertEquals(42, create("https://gitlab.example.com/group/sub/catalog.git").number());
        assertEquals(paginated ? 3 : 2, requests.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "invalid json"})
    void conflictWithoutUsableMatchReportsCreationFailure(String lookupBody) {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            respond(exchange, "POST".equals(exchange.getRequestMethod()) ? 409 : 200,
                    "POST".equals(exchange.getRequestMethod()) ? "conflict" : lookupBody);
        });
        server.start();
        ValidationException error = assertThrows(ValidationException.class,
                () -> create("https://gitlab.example.com/group/catalog.git"));
        assertTrue(error.getMessage().contains("HTTP 409"));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 422, 500})
    void creationErrorsAreReportedWithoutSearching(int status) {
        respondWith(status, "{\"message\":\"failure\"}");
        ValidationException error = assertThrows(ValidationException.class,
                () -> create("https://gitlab.example.com/group/catalog.git"));
        assertTrue(error.getMessage().contains("HTTP " + status));
        assertEquals(1, requests.size());
    }

    @ParameterizedTest
    @CsvSource({"opened,false,false", "locked,false,false", "closed,false,true", "merged,true,true"})
    void fetchesMergeRequestState(String state, boolean merged, boolean closed) throws Exception {
        respondWith(200, "{\"state\":\"" + state + "\",\"merge_commit_sha\":null}");
        assertEquals(new PrState(merged, closed, null), client.fetchPrState(
                new PrCoordinates("group/sub", "catalog", 42), "secret", "gitlab", baseUrl(), "bot"));
        RequestCapture request = requests.getFirst();
        assertEquals("GET", request.method());
        assertEquals("/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests/42", request.uri().getRawPath());
        assertEquals("secret", request.token());
    }

    @Test
    void mergedStateIncludesCommitSha() throws Exception {
        assertEquals(new PrState(true, true, "merge-sha"), client.parsePrState(
                "{\"state\":\"merged\",\"merge_commit_sha\":\"merge-sha\",\"squash_commit_sha\":\"squash-sha\"}"));
        assertEquals(new PrState(true, true, "squash-sha"), client.parsePrState(
                "{\"state\":\"merged\",\"merge_commit_sha\":null,\"squash_commit_sha\":\"squash-sha\"}"));
    }

    @Test
    void fetchCanUseNumericProjectIdAndAnonymousAccess() throws Exception {
        respondWith(200, "{\"state\":\"opened\"}");
        assertEquals(new PrState(false, false, null), client.fetchPrState(
                new PrCoordinates("", "123", 42), null, "gitlab", baseUrl(), null));
        assertEquals("/api/v4/projects/123/merge_requests/42", requests.getFirst().uri().getRawPath());
        assertNull(requests.getFirst().token());
    }

    @Test
    void unsuccessfulFetchReturnsNoState() throws Exception {
        respondWith(404, "{}");
        assertNull(client.fetchPrState(new PrCoordinates("group", "catalog", 42),
                "secret", "gitlab", baseUrl(), "bot"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void missingCredentialsOrBaseUrlAreRejected(String missing) {
        assertThrows(ValidationException.class, () -> client.createOrFindPullRequest(
                "https://gitlab.example.com/group/catalog.git", "main", "gitlab", baseUrl(), missing,
                "bot", "feature", "Title", "Body"));
        assertThrows(ValidationException.class, () -> client.createOrFindPullRequest(
                "https://gitlab.example.com/group/catalog.git", "main", "gitlab", missing, "secret",
                "bot", "feature", "Title", "Body"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"https://gitlab.example.com/catalog.git", "git@gitlab.example.com:",
            "https://gitlab.example.com/group//catalog.git"})
    void missingOrInvalidProjectPathIsRejected(String repoUrl) {
        assertThrows(ValidationException.class, () -> create(repoUrl));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://gitlab.example.com/group/sub/catalog/-/merge_requests/42",
            "https://gitlab.example.com/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests/42"
    })
    void routerPreservesSubgroupsInMergeRequestUrls(String url) {
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(client));
        assertEquals(new PrCoordinates("group/sub", "catalog", 42), router.parsePrUrl(url));
    }

    @Test
    void routerParsesNumericProjectApiUrl() {
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(client));
        assertEquals(new PrCoordinates("", "123", 42),
                router.parsePrUrl("https://gitlab.example.com/api/v4/projects/123/merge_requests/42"));
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 307, 308})
    void followsProjectRedirectsPreservingPostBodyAndAuthentication(int redirectStatus) throws Exception {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if (exchange.getRequestURI().getPath().contains("/projects/123/")) {
                respond(exchange, 201, MR_JSON);
            } else {
                exchange.getResponseHeaders().add("Location", "/api/v4/projects/123/merge_requests");
                respond(exchange, redirectStatus, "{}");
            }
        });
        server.start();
        assertEquals(42, create("https://gitlab.example.com/group/sub/catalog.git").number());
        assertEquals(2, requests.size());
        assertEquals("POST", requests.get(1).method());
        assertEquals(requests.getFirst().body(), requests.get(1).body());
        assertEquals("secret", requests.get(1).token());
    }

    @Test
    void followsRedirectWhenPollingMovedProject() throws Exception {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if (exchange.getRequestURI().getPath().contains("/projects/123/")) {
                respond(exchange, 200, "{\"state\":\"merged\",\"merge_commit_sha\":\"abc\"}");
            } else {
                exchange.getResponseHeaders().add("Location", baseUrl() + "/api/v4/projects/123/merge_requests/42");
                respond(exchange, 301, "{}");
            }
        });
        server.start();
        assertEquals(new PrState(true, true, "abc"), client.fetchPrState(
                new PrCoordinates("group/sub", "catalog", 42), "secret", "gitlab", baseUrl(), "bot"));
        assertEquals(2, requests.size());
        assertEquals("secret", requests.get(1).token());
    }

    @Test
    void followsLinkPaginationWithoutNumericHeader() {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if ("POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 409, "conflict");
            } else if (exchange.getRequestURI().getRawQuery().contains("cursor=next-page")) {
                respond(exchange, 200, "[" + MR_JSON + "]");
            } else {
                String url = baseUrl() + "/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests?cursor=next-page";
                exchange.getResponseHeaders().add("Link", "<" + baseUrl() + "/api/v4/projects/123/merge_requests?page=1>; rel=\"prev\", <" + url + ">; title=\"next page\"; rel=\"next\"");
                respond(exchange, 200, "[{\"source_project_id\":456,\"target_project_id\":123}]");
            }
        });
        server.start();
        assertEquals(42, create("https://gitlab.example.com/group/sub/catalog.git").number());
        assertEquals(3, requests.size());
        assertEquals("cursor=next-page", requests.get(2).uri().getRawQuery());
        assertEquals("secret", requests.get(2).token());
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://gitlab.example.com/gitlab/group/sub/catalog.git",
            "git@gitlab.example.com:group/sub/catalog.git",
            "ssh://git@gitlab.example.com/group/sub/catalog.git"})
    void stripsInstallationPrefixOnlyFromHttpCloneUrls(String repo) {
        respondWith(201, MR_JSON);
        client.createOrFindPullRequest(repo, "main", "gitlab", baseUrl() + "/gitlab",
                "secret", "bot", "feature", "Title", "Body");
        assertEquals("/gitlab/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests", requests.getFirst().uri().getRawPath());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void neverSendsCredentialsToAnotherServerFromRedirectOrLink(boolean pagination) throws Exception {
        HttpServer other = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> leakedTokens = new CopyOnWriteArrayList<>();
        other.createContext("/", exchange -> {
            leakedTokens.add(String.valueOf(exchange.getRequestHeaders().getFirst("PRIVATE-TOKEN")));
            respond(exchange, 200, "{}");
        });
        other.start();
        try {
            server.createContext("/", exchange -> {
                requests.add(capture(exchange));
                String otherUrl = "http://127.0.0.1:" + other.getAddress().getPort() + "/api/v4/projects/123/merge_requests";
                if (!pagination) {
                    exchange.getResponseHeaders().add("Location", otherUrl);
                    respond(exchange, 301, "{}");
                } else if ("POST".equals(exchange.getRequestMethod())) {
                    respond(exchange, 409, "conflict");
                } else {
                    exchange.getResponseHeaders().add("Link", "<" + otherUrl + ">; rel=\"next\"");
                    respond(exchange, 200, "[{\"source_project_id\":456,\"target_project_id\":123}]");
                }
            });
            server.start();
            assertThrows(ValidationException.class, () -> create("https://gitlab.example.com/group/sub/catalog.git"));
            assertTrue(leakedTokens.isEmpty());
        } finally {
            other.stop(0);
        }
    }

    @Test
    void redirectLoopTerminates() {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            exchange.getResponseHeaders().add("Location", exchange.getRequestURI().toString());
            respond(exchange, 301, "{}");
        });
        server.start();
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () ->
                assertThrows(ValidationException.class, () -> create("https://gitlab.example.com/group/sub/catalog.git")));
        assertTrue(requests.size() <= 6);
    }

    @ParameterizedTest
    @ValueSource(strings = {"rebased-head", "common-ancestor"})
    void verifiesFastForwardShaAgainstTargetHistory(String ancestor) throws Exception {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if (exchange.getRequestURI().getPath().endsWith("/repository/merge_base")) {
                respond(exchange, 200, "{\"id\":\"" + ancestor + "\"}");
            } else {
                respond(exchange, 200, "{\"state\":\"merged\",\"sha\":\"rebased-head\",\"source_branch\":\"publish/catalog\",\"target_branch\":\"release/a+b\",\"merge_commit_sha\":null,\"squash_commit_sha\":null}");
            }
        });
        server.start();
        PrState state = client.fetchPrState(new PrCoordinates("group/sub", "catalog", 42),
                "secret", "gitlab", baseUrl(), "bot");
        assertEquals(new PrState(true, true, "rebased-head".equals(ancestor) ? "rebased-head" : null,
                "publish/catalog", "release/a+b", "rebased-head"), state);
        assertEquals(2, requests.size());
        assertEquals("/api/v4/projects/group%2Fsub%2Fcatalog/repository/merge_base", requests.get(1).uri().getRawPath());
        assertEquals("refs%5B%5D=rebased-head&refs%5B%5D=refs%2Fheads%2Frelease%2Fa%2Bb", requests.get(1).uri().getRawQuery());
        assertEquals("secret", requests.get(1).token());
    }

    @Test
    void unavailableFastForwardVerificationDoesNotInventCommitSha() throws Exception {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if (exchange.getRequestURI().getPath().endsWith("/repository/merge_base")) {
                respond(exchange, 404, "{}");
            } else {
                respond(exchange, 200, "{\"state\":\"merged\",\"sha\":\"old-head\",\"target_branch\":\"main\"}");
            }
        });
        server.start();
        assertEquals(new PrState(true, true, null, null, "main", "old-head"), client.fetchPrState(
                new PrCoordinates("group", "catalog", 42), "secret", "gitlab", baseUrl(), "bot"));
        assertEquals(2, requests.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/gitlab/group/sub/catalog/-/merge_requests/42",
            "/gitlab/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests/42"})
    void configuredPathPatternsSupportRelativeInstallations(String path) throws Exception {
        respondWith(200, "{\"state\":\"opened\"}");
        ScmProviderProperties properties = ScmProviderTestProperties.create();
        ScmProviderProperties.Provider config = properties.requireProvider("gitlab");
        config.setUiPrPath("^/gitlab" + config.getUiPrPath().substring(1));
        config.setApiPrPath("^/gitlab" + config.getApiPrPath().substring(1));
        client = new GitlabScmApiClient(properties);
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(client));
        PrCoordinates pr = router.parsePrUrl("https://gitlab.example.com" + path);
        assertEquals(new PrCoordinates("group/sub", "catalog", 42), pr);
        client.fetchPrState(pr, "secret", "gitlab", baseUrl() + "/gitlab", "bot");
        assertEquals("/gitlab/api/v4/projects/group%2Fsub%2Fcatalog/merge_requests/42", requests.getFirst().uri().getRawPath());
    }

    @ParameterizedTest
    @ValueSource(strings = {"group/api/v4/projects/sub", "api/v4/projects/sub", "gitlab/group"})
    void uiNamespaceIsPreserved(String namespace) {
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(client));
        assertEquals(new PrCoordinates(namespace, "catalog", 42), router.parsePrUrl(
                "https://gitlab.example.com/" + namespace + "/catalog/-/merge_requests/42"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/api/v40/projects/123", "/api/v4/../admin",
            "/api/v4/%2e%2e/admin", "/api/v4/projects/123#fragment"})
    void rejectsRedirectsOutsideApiScope(String location) {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            exchange.getResponseHeaders().add("Location", location);
            respond(exchange, 301, "{}");
        });
        server.start();
        assertThrows(ValidationException.class, () -> create("https://gitlab.example.com/group/sub/catalog.git"));
        assertEquals(1, requests.size());
    }

    @Test
    void seeOtherRedirectRetrievesRepresentationWithGet() {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if (exchange.getRequestURI().getPath().endsWith("/42")) {
                respond(exchange, 200, MR_JSON);
            } else {
                exchange.getResponseHeaders().add("Location", "/api/v4/projects/123/merge_requests/42");
                respond(exchange, 303, "{}");
            }
        });
        server.start();
        assertEquals(42, create("https://gitlab.example.com/group/sub/catalog.git").number());
        assertEquals("GET", requests.get(1).method());
        assertEquals("", requests.get(1).body());
        assertNull(requests.get(1).contentType());
        assertEquals("secret", requests.get(1).token());
    }

    @Test
    void conflictAfterRedirectUsesResolvedProjectAndQueryOnlyNextLink() {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if (!exchange.getRequestURI().getPath().contains("/projects/123/")) {
                exchange.getResponseHeaders().add("Location", "/api/v4/projects/123/merge_requests");
                respond(exchange, 301, "{}");
            } else if ("POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 409, "conflict");
            } else if ("cursor=last".equals(exchange.getRequestURI().getRawQuery())) {
                respond(exchange, 200, "[" + MR_JSON + "]");
            } else {
                exchange.getResponseHeaders().add("Link", "<?cursor=last>; rel=next");
                respond(exchange, 200, "[{\"source_project_id\":456,\"target_project_id\":123}]");
            }
        });
        server.start();
        assertEquals(42, create("https://gitlab.example.com/group/sub/catalog.git").number());
        assertEquals(4, requests.size());
        assertEquals("/api/v4/projects/123/merge_requests", requests.get(3).uri().getRawPath());
        assertEquals("cursor=last", requests.get(3).uri().getRawQuery());
    }

    @Test
    void repeatedNextLinkTerminatesConflictLookup() {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            if ("POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 409, "conflict");
            } else {
                exchange.getResponseHeaders().add("Link", "<" + exchange.getRequestURI() + ">; rel=\"next\"");
                respond(exchange, 200, "[{\"source_project_id\":456,\"target_project_id\":123}]");
            }
        });
        server.start();
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () ->
                assertThrows(ValidationException.class, () -> create("https://gitlab.example.com/group/sub/catalog.git")));
        assertEquals(2, requests.size());
    }

    private PrResult create(String repoUrl) {
        return client.createOrFindPullRequest(repoUrl, "release/1", "gitlab", baseUrl(),
                "secret", "bot", "feature/a+b", "Publish Catalog", "Publication body");
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void respondWith(int status, String body) {
        server.createContext("/", exchange -> {
            requests.add(capture(exchange));
            respond(exchange, status, body);
        });
        server.start();
    }

    private RequestCapture capture(HttpExchange exchange) throws IOException {
        return new RequestCapture(exchange.getRequestMethod(), exchange.getRequestURI(),
                exchange.getRequestHeaders().getFirst("PRIVATE-TOKEN"),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                exchange.getRequestHeaders().getFirst("Accept"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private record RequestCapture(String method, URI uri, String token, String contentType, String accept, String body) {
    }
}
