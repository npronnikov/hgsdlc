package ru.hgd.sdlc.application.publication;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

class ScmApiClientTest {

    private ScmApiClient client;
    private ScmProviderRegistry router;
    private ScmPrService prService;
    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        client = new BitbucketScmApiClient(ScmProviderTestProperties.create());
        ScmApiClientRouter routerBean = new ScmApiClientRouter(List.of(client));
        router = routerBean;
        prService = routerBean;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void bitbucketClientExposesProviderMetadata() {
        Assertions.assertEquals("bitbucket", client.provider());
        Assertions.assertEquals("Bitbucket Server", client.displayName());
        Assertions.assertFalse(client.isDefaultProvider());
        Assertions.assertEquals("", client.defaultApiBaseUrl());
    }

    @Test
    void routerAcceptsBitbucketUrlsAndProviderValues() {
        Assertions.assertEquals("bitbucket", router.normalizeScmProvider("Bitbucket"));
        Assertions.assertEquals("", router.normalizeScmApiBaseUrl("bitbucket", ""));

        PrCoordinates pr = prService.parsePrUrl("https://bitbucket.example.com/projects/PRJ/repos/catalog/pull-requests/77");
        Assertions.assertNotNull(pr);
        Assertions.assertEquals("PRJ", pr.owner());
        Assertions.assertEquals("catalog", pr.repo());
        Assertions.assertEquals(77, pr.number());
    }

    @Test
    void githubClientParsesPrState() throws Exception {
        GithubScmApiClient githubClient = new GithubScmApiClient(ScmProviderTestProperties.create());

        PrState state = githubClient.parsePrState("""
                {
                  "state": "closed",
                  "merged": true,
                  "merge_commit_sha": "abc123"
                }
                """);

        Assertions.assertTrue(state.merged());
        Assertions.assertTrue(state.closed());
        Assertions.assertEquals("abc123", state.mergeCommitSha());
    }

    @Test
    void gitVerseClientParsesPrState() throws Exception {
        GitVerseScmApiClient gitVerseClient = new GitVerseScmApiClient(ScmProviderTestProperties.create());

        PrState state = gitVerseClient.parsePrState("""
                {
                  "state": "closed",
                  "merged": true,
                  "merge_commit_sha": "def456"
                }
                """);

        Assertions.assertTrue(state.merged());
        Assertions.assertTrue(state.closed());
        Assertions.assertEquals("def456", state.mergeCommitSha());
    }

    @Test
    void gitVerseClientNormalizesApiBaseUrlAndUsesBearerAuth() throws Exception {
        GitVerseScmApiClient gitVerseClient = new GitVerseScmApiClient(ScmProviderTestProperties.create());
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/repos/PRJ/catalog/pulls", exchange -> {
            RequestCapture capture = capture(exchange);
            requests.add(capture);
            Assertions.assertEquals("POST", exchange.getRequestMethod());
            // GitVerse public API требует vendored Accept (иначе 415) — см. ACCEPT_HEADER в клиенте
            Assertions.assertEquals("application/vnd.gitverse.object+json;version=1", firstHeader(exchange, "Accept"));
            Assertions.assertEquals("application/json", firstHeader(exchange, "Content-Type"));
            Assertions.assertEquals("Bearer secret", firstHeader(exchange, "Authorization"));
            Assertions.assertTrue(capture.body().contains("\"title\":\"Publish Catalog\""));
            Assertions.assertTrue(capture.body().contains("\"head\":\"feature/gitea\""));
            Assertions.assertTrue(capture.body().contains("\"base\":\"main\""));
            respond(exchange, 201, """
                    {
                      "number": 88,
                      "state": "open",
                      "html_url": "http://127.0.0.1/repos/PRJ/catalog/pulls/88"
                    }
                    """);
        });
        server.start();

        PrResult result = gitVerseClient.createOrFindPullRequest(
                "https://gitverse.ru/PRJ/catalog.git",
                "main",
                "gitea",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/gitea",
                "Publish Catalog",
                "Body"
        );

        Assertions.assertEquals(1, requests.size());
        Assertions.assertEquals("http://127.0.0.1/repos/PRJ/catalog/pulls/88", result.url());
        Assertions.assertEquals(88, result.number());
    }

    @Test
    void gitVerseClientFallsBackToExistingPrOnDuplicateValidationError() throws Exception {
        // GitVerse отвечает 400 VALIDATION_ERROR (а не Gitea-409) на дубликат открытого PR
        // и отвергает параметр limit — фолбэк ищет пары веток в ?state=open&per_page=..&page=..
        GitVerseScmApiClient gitVerseClient = new GitVerseScmApiClient(ScmProviderTestProperties.create());
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/repos/PRJ/catalog/pulls", exchange -> {
            RequestCapture capture = capture(exchange);
            requests.add(capture);
            if ("POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 400, """
                        {"error":{"code":"VALIDATION_ERROR","message":"Invalid request parameters","status":"400"}}
                        """);
                return;
            }
            Assertions.assertEquals("GET", exchange.getRequestMethod());
            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
            Assertions.assertEquals("open", query.get("state"));
            Assertions.assertEquals("50", query.get("per_page"));
            Assertions.assertNull(query.get("limit"));
            respond(exchange, 200, """
                    [
                      {
                        "number": 88,
                        "state": "open",
                        "html_url": "http://127.0.0.1/repos/PRJ/catalog/pulls/88",
                        "base": {"ref": "main"},
                        "head": {"ref": "feature/gitea"}
                      }
                    ]
                    """);
        });
        server.start();

        PrResult result = gitVerseClient.createOrFindPullRequest(
                "https://gitverse.ru/PRJ/catalog.git",
                "main",
                "gitea",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/gitea",
                "Publish Catalog",
                "Body"
        );

        Assertions.assertEquals("http://127.0.0.1/repos/PRJ/catalog/pulls/88", result.url());
        Assertions.assertEquals(88, result.number());
        Assertions.assertEquals(2, requests.size());
    }

    @Test
    void sourceControlClientUsesTenantAwarePullRequestEndpoint() throws Exception {
        SourceControlScmApiClient sourceControlClient = new SourceControlScmApiClient(ScmProviderTestProperties.create());
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/sc/api/v3/repos/test-tenant/test-owner/test-repo/pulls", exchange -> {
            RequestCapture capture = capture(exchange);
            requests.add(capture);
            Assertions.assertEquals("POST", exchange.getRequestMethod());
            Assertions.assertEquals("application/json", firstHeader(exchange, "Accept"));
            Assertions.assertEquals("application/json", firstHeader(exchange, "Content-Type"));
            Assertions.assertEquals("Bearer secret", firstHeader(exchange, "Authorization"));
            Assertions.assertTrue(capture.body().contains("\"title\":\"My cool feature\""));
            Assertions.assertTrue(capture.body().contains("\"head\":\"feature/my-branch\""));
            Assertions.assertTrue(capture.body().contains("\"base\":\"main\""));
            Assertions.assertTrue(capture.body().contains("\"body\":\"## Done\""));
            respond(exchange, 201, """
                    {
                      "index": 109,
                      "state": "open",
                      "html_url": "http://127.0.0.1/sc/pulls/109"
                    }
                    """);
        });
        server.start();

        PrResult result = sourceControlClient.createOrFindPullRequest(
                "https://scm.example.com/scm/test-owner/test-repo.git",
                "main",
                "source-control",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/my-branch",
                "My cool feature",
                "## Done"
        );

        Assertions.assertEquals(1, requests.size());
        Assertions.assertEquals("http://127.0.0.1/sc/pulls/109", result.url());
        Assertions.assertEquals(109, result.number());
    }

    @Test
    void sourceControlClientResolvesTenantFromConfiguredHost() {
        SourceControlScmApiClient sourceControlClient = new SourceControlScmApiClient(ScmProviderTestProperties.create());

        Assertions.assertEquals("test-tenant", sourceControlClient.resolveTenantId("https://api.scm.example.com"));
        Assertions.assertEquals("test-tenant", sourceControlClient.resolveTenantId("http://127.0.0.1:8080"));
    }

    @Test
    void sourceControlClientOmitsOptionalBodyWhenDescriptionIsMissing() throws Exception {
        SourceControlScmApiClient sourceControlClient = new SourceControlScmApiClient(ScmProviderTestProperties.create());
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/sc/api/v3/repos/test-tenant/test-owner/test-repo/pulls", exchange -> {
            RequestCapture capture = capture(exchange);
            requests.add(capture);
            Assertions.assertFalse(capture.body().contains("\"body\""));
            respond(exchange, 201, """
                    {"index": 111, "url": "http://127.0.0.1/sc/pulls/111"}
                    """);
        });
        server.start();

        PrResult result = sourceControlClient.createOrFindPullRequest(
                "https://scm.example.com/scm/test-owner/test-repo.git",
                "main",
                "source-control",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/my-branch",
                "My cool feature",
                null
        );

        Assertions.assertEquals(1, requests.size());
        Assertions.assertEquals("http://127.0.0.1/sc/pulls/111", result.url());
        Assertions.assertEquals(111, result.number());
    }

    @Test
    void sourceControlClientFallsBackToRelativeLocation() throws Exception {
        SourceControlScmApiClient sourceControlClient = new SourceControlScmApiClient(ScmProviderTestProperties.create());
        String location = "repos/test-tenant/test-owner/test-repo/pulls/112";
        server.createContext("/sc/api/v3/repos/test-tenant/test-owner/test-repo/pulls", exchange -> {
            exchange.getResponseHeaders().set("Location", location);
            respond(exchange, 201, "{}");
        });
        server.start();

        PrResult result = sourceControlClient.createOrFindPullRequest(
                "https://scm.example.com/scm/test-owner/test-repo.git",
                "main",
                "source-control",
                baseUrl() + "/sc/api/v3",
                "secret",
                "git-bot",
                "feature/my-branch",
                "My cool feature",
                null
        );

        Assertions.assertEquals(baseUrl() + "/sc/api/v3/" + location, result.url());
        Assertions.assertEquals(112, result.number());
    }

    @Test
    void sourceControlClientParsesSwaggerPrState() throws Exception {
        SourceControlScmApiClient sourceControlClient = new SourceControlScmApiClient(ScmProviderTestProperties.create());
        server.createContext("/sc/api/v3/repos/test-tenant/test-owner/test-repo/pulls/113", exchange -> {
            Assertions.assertEquals("GET", exchange.getRequestMethod());
            Assertions.assertEquals("Bearer secret", firstHeader(exchange, "Authorization"));
            respond(exchange, 200, """
                    {
                      "index": 113,
                      "state": "merged",
                      "merge_commit_sha": "abc123"
                    }
                    """);
        });
        server.start();

        PrState state = sourceControlClient.fetchPrState(
                new PrCoordinates("test-owner", "test-repo", 113),
                "secret",
                "source-control",
                baseUrl(),
                "git-bot"
        );

        Assertions.assertNotNull(state);
        Assertions.assertTrue(state.merged());
        Assertions.assertTrue(state.closed());
        Assertions.assertEquals("abc123", state.mergeCommitSha());
    }

    @Test
    void sourceControlClientRejectsSwaggerLengthViolations() {
        SourceControlScmApiClient sourceControlClient = new SourceControlScmApiClient(ScmProviderTestProperties.create());

        assertSourceControlValidationMessage(sourceControlClient, "main", "feature", "", null, "title is required");
        assertSourceControlValidationMessage(sourceControlClient, "main", "", "title", null, "head is required");
        assertSourceControlValidationMessage(sourceControlClient, "", "feature", "title", null, "base is required");
        assertSourceControlValidationMessage(sourceControlClient, "main", "feature", "x".repeat(101), null, "title must not exceed 100 characters");
        assertSourceControlValidationMessage(sourceControlClient, "main", "x".repeat(101), "title", null, "head must not exceed 100 characters");
        assertSourceControlValidationMessage(sourceControlClient, "x".repeat(101), "feature", "title", null, "base must not exceed 100 characters");
        assertSourceControlValidationMessage(sourceControlClient, "main", "feature", "title", "x".repeat(513), "body must not exceed 512 characters");
    }

    @Test
    void routerCreatesSourceControlPullRequestFromSpacedProviderName() throws Exception {
        SourceControlScmApiClient sourceControlClient = new SourceControlScmApiClient(ScmProviderTestProperties.create());
        ScmPrService sourceControlRouter = new ScmApiClientRouter(List.of(sourceControlClient));
        server.createContext("/sc/api/v3/repos/test-tenant/test-owner/test-repo/pulls", exchange ->
                respond(exchange, 201, """
                        {"index": 114, "html_url": "http://127.0.0.1/sc/pulls/114"}
                        """));
        server.start();

        PrResult result = sourceControlRouter.createOrFindPullRequest(
                ScmPrService.CallScope.UNSCOPED,
                "https://scm.example.com/scm/test-owner/test-repo.git",
                "main",
                "source control",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/my-branch",
                "My cool feature",
                null
        );

        Assertions.assertEquals(114, result.number());
    }

    @Test
    void createPullRequestUsesBitbucketServerPayload() throws Exception {
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/rest/api/1.0/projects/PRJ/repos/catalog/pull-requests", exchange -> {
            RequestCapture capture = capture(exchange);
            requests.add(capture);
            Assertions.assertEquals("POST", exchange.getRequestMethod());
            Assertions.assertEquals("application/json", firstHeader(exchange, "Accept"));
            Assertions.assertEquals("application/json", firstHeader(exchange, "Content-Type"));
            Assertions.assertEquals("Bearer secret", firstHeader(exchange, "Authorization"));
            Assertions.assertTrue(capture.body().contains("\"fromRef\""));
            Assertions.assertTrue(capture.body().contains("\"toRef\""));
            Assertions.assertTrue(capture.body().contains("\"refs/heads/feature/bitbucket\""));
            Assertions.assertFalse(capture.body().contains("\"state\""));
            Assertions.assertFalse(capture.body().contains("\"open\""));
            Assertions.assertFalse(capture.body().contains("\"closed\""));
            Assertions.assertFalse(capture.body().contains("\"locked\""));
            respond(exchange, 201, """
                    {
                      "id": 101,
                      "state": "OPEN",
                      "open": true,
                      "closed": false,
                      "links": {
                        "self": [{"href": "http://127.0.0.1/pull-requests/101"}]
                      }
                    }
                    """);
        });
        server.start();

        PrResult result = client.createOrFindPullRequest(
                "https://bitbucket.example.com/scm/PRJ/catalog.git",
                "main",
                "bitbucket",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/bitbucket",
                "Publish Catalog",
                "Automated publication from SDLC"
        );

        Assertions.assertEquals("http://127.0.0.1/pull-requests/101", result.url());
        Assertions.assertEquals(101, result.number());
        Assertions.assertEquals(1, requests.size());
        Assertions.assertEquals("POST", requests.get(0).method());
    }

    @Test
    void createOrFindPullRequestFallsBackToBitbucketSearchOnConflict() throws Exception {
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/rest/api/1.0/projects/PRJ/repos/catalog/pull-requests", exchange -> {
            requests.add(capture(exchange));
            if ("POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 409, """
                        {"errors":[{"message":"A pull request between the two branches already exists."}]}
                        """);
                return;
            }
            Assertions.assertEquals("GET", exchange.getRequestMethod());
            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
            Assertions.assertEquals("OPEN", query.get("state"));
            Assertions.assertEquals("OUTGOING", query.get("direction"));
            Assertions.assertEquals("refs/heads/main", query.get("at"));
            Assertions.assertEquals("100", query.get("limit"));
            Assertions.assertEquals("Bearer secret", firstHeader(exchange, "Authorization"));
            respond(exchange, 200, """
                    {
                      "size": 1,
                      "limit": 25,
                      "isLastPage": true,
                      "values": [
                        {
                          "id": 101,
                          "state": "OPEN",
                          "open": true,
                          "closed": false,
                          "fromRef": {
                            "id": "refs/heads/feature/bitbucket",
                            "repository": {"project": {"key": "PRJ"}, "slug": "catalog"}
                          },
                          "toRef": {
                            "id": "refs/heads/main",
                            "repository": {"project": {"key": "PRJ"}, "slug": "catalog"}
                          },
                          "links": {
                            "self": [{"href": "http://127.0.0.1/rest/api/1.0/projects/PRJ/repos/catalog/pull-requests/101"}]
                          }
                        }
                      ],
                      "start": 0
                    }
                    """);
        });
        server.start();

        PrResult result = client.createOrFindPullRequest(
                "https://bitbucket.example.com/scm/PRJ/catalog.git",
                "main",
                "bitbucket",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/bitbucket",
                "Catalog",
                "Body"
        );

        Assertions.assertEquals("http://127.0.0.1/rest/api/1.0/projects/PRJ/repos/catalog/pull-requests/101", result.url());
        Assertions.assertEquals(101, result.number());
        Assertions.assertEquals(2, requests.size());
    }

    @Test
    void fetchPrStateParsesBitbucketMergedState() throws Exception {
        server.createContext("/rest/api/1.0/projects/PRJ/repos/catalog/pull-requests/101", exchange -> {
            Assertions.assertEquals("GET", exchange.getRequestMethod());
            Assertions.assertEquals("application/json", firstHeader(exchange, "Accept"));
            Assertions.assertEquals("Bearer secret", firstHeader(exchange, "Authorization"));
            respond(exchange, 200, """
                    {
                      "id": 101,
                      "state": "MERGED",
                      "open": false,
                      "closed": true,
                      "links": {
                        "self": [{"href": "http://127.0.0.1/rest/api/1.0/projects/PRJ/repos/catalog/pull-requests/101"}]
                      }
                    }
                    """);
        });
        server.start();

        PrState state = client.fetchPrState(
                new PrCoordinates("PRJ", "catalog", 101),
                "secret",
                "bitbucket",
                baseUrl(),
                "git-bot"
        );

        Assertions.assertNotNull(state);
        Assertions.assertTrue(state.merged());
        Assertions.assertTrue(state.closed());
        Assertions.assertNull(state.mergeCommitSha());
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private RequestCapture capture(HttpExchange exchange) throws IOException {
        RequestCapture capture = new RequestCapture(
                exchange.getRequestMethod(),
                exchange.getRequestURI(),
                exchange.getRequestHeaders(),
                readBody(exchange)
        );
        return capture;
    }

    private String readBody(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private String firstHeader(HttpExchange exchange, String name) {
        return exchange.getRequestHeaders().getFirst(name);
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private void assertSourceControlValidationMessage(
            SourceControlScmApiClient sourceControlClient,
            String base,
            String head,
            String title,
            String body,
            String expectedMessage
    ) {
        ru.hgd.sdlc.domain.shared.ValidationException exception = Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> sourceControlClient.createOrFindPullRequest(
                        "https://scm.example.com/scm/test-owner/test-repo.git",
                        base,
                        "source-control",
                        baseUrl(),
                        "secret",
                        "git-bot",
                        head,
                        title,
                        body
                )
        );
        Assertions.assertEquals(expectedMessage, exception.getMessage());
    }

    private Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> result = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return result;
        }
        for (String part : rawQuery.split("&")) {
            String[] pieces = part.split("=", 2);
            String key = URLDecoder.decode(pieces[0], StandardCharsets.UTF_8);
            String value = pieces.length > 1 ? URLDecoder.decode(pieces[1], StandardCharsets.UTF_8) : "";
            result.put(key, value);
        }
        return result;
    }

    private record RequestCapture(String method, URI uri, com.sun.net.httpserver.Headers headers, String body) {
    }
}
