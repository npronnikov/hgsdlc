package ru.hgd.sdlc.application.publication;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

class BitbucketCloudScmApiClientTest {

    private BitbucketCloudScmApiClient client;
    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        client = new BitbucketCloudScmApiClient(ScmProviderTestProperties.create());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void cloudClientExposesProviderMetadata() {
        Assertions.assertEquals("bitbucket-cloud", client.provider());
        Assertions.assertEquals("Bitbucket Cloud", client.displayName());
        Assertions.assertFalse(client.isDefaultProvider());
        Assertions.assertEquals("https://api.bitbucket.org/2.0", client.defaultApiBaseUrl());
    }

    @Test
    void createPullRequestUsesBitbucketCloudPayload() throws Exception {
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/repositories/PRJ/catalog/pullrequests", exchange -> {
            requests.add(capture(exchange));
            Assertions.assertEquals("POST", exchange.getRequestMethod());
            Assertions.assertEquals("application/json", firstHeader(exchange, "Accept"));
            Assertions.assertEquals("application/json", firstHeader(exchange, "Content-Type"));
            Assertions.assertEquals("Bearer secret", firstHeader(exchange, "Authorization"));
            Assertions.assertTrue(requests.get(0).body().contains("\"source\""));
            Assertions.assertTrue(requests.get(0).body().contains("\"destination\""));
            Assertions.assertTrue(requests.get(0).body().contains("\"name\":\"feature/cloud\""));
            respond(exchange, 201, """
                    {
                      "id": 201,
                      "state": "OPEN",
                      "links": {
                        "html": {
                          "href": "http://127.0.0.1/pullrequests/201"
                        }
                      }
                    }
                    """);
        });
        server.start();

        PrResult result = client.createOrFindPullRequest(
                "https://bitbucket.org/PRJ/catalog.git",
                "main",
                "bitbucket-cloud",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/cloud",
                "Publish Catalog",
                "Automated publication from SDLC"
        );

        Assertions.assertEquals("http://127.0.0.1/pullrequests/201", result.url());
        Assertions.assertEquals(201, result.number());
        Assertions.assertEquals(1, requests.size());
    }

    @Test
    void createOrFindPullRequestFallsBackToBitbucketCloudSearchOnConflict() throws Exception {
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/repositories/PRJ/catalog/pullrequests", exchange -> {
            requests.add(capture(exchange));
            if ("POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 409, """
                        {"message":"conflict"}
                        """);
                return;
            }
            Assertions.assertEquals("GET", exchange.getRequestMethod());
            Assertions.assertEquals("state=OPEN&pagelen=100", exchange.getRequestURI().getRawQuery());
            respond(exchange, 200, """
                    {
                      "values": [
                        {
                          "id": 201,
                          "state": "OPEN",
                          "source": {
                            "branch": {
                              "name": "feature/cloud"
                            }
                          },
                          "destination": {
                            "branch": {
                              "name": "main"
                            }
                          },
                          "links": {
                            "html": {
                              "href": "http://127.0.0.1/pullrequests/201"
                            }
                          }
                        }
                      ]
                    }
                    """);
        });
        server.start();

        PrResult result = client.createOrFindPullRequest(
                "https://bitbucket.org/PRJ/catalog.git",
                "main",
                "bitbucket-cloud",
                baseUrl(),
                "secret",
                "git-bot",
                "feature/cloud",
                "Catalog",
                "Body"
        );

        Assertions.assertEquals("http://127.0.0.1/pullrequests/201", result.url());
        Assertions.assertEquals(201, result.number());
        Assertions.assertEquals(2, requests.size());
    }

    @Test
    void reconciliationDoesNotAdoptAForkPullRequestWithTheSameBranch() throws Exception {
        List<RequestCapture> requests = new ArrayList<>();
        server.createContext("/repositories/PRJ/catalog/pullrequests", exchange -> {
            requests.add(capture(exchange));
            respond(exchange, 200, """
                    {"values":[
                      {"id":99,"source":{"branch":{"name":"publish/branch"},"repository":{"uuid":"fork"}},
                        "destination":{"branch":{"name":"main"},"repository":{"uuid":"catalog"}},
                        "links":{"html":{"href":"https://example.test/pullrequests/99"}}},
                      {"id":42,"source":{"branch":{"name":"publish/branch"},"repository":{"uuid":"catalog"}},
                        "destination":{"branch":{"name":"main"},"repository":{"uuid":"catalog"}},
                        "links":{"html":{"href":"https://example.test/pullrequests/42"}}}
                    ]}
                    """);
        });
        server.start();

        var result = client.findExistingPullRequest("https://bitbucket.org/PRJ/catalog.git", "main",
                "bitbucket-cloud", baseUrl(), "secret", "git-bot", "publish/branch");

        Assertions.assertEquals(42, result.orElseThrow().number());
        Assertions.assertEquals(1, requests.size());
        Assertions.assertEquals("GET", requests.getFirst().method());
    }

    @Test
    void fetchPrStateParsesBitbucketCloudMergedState() throws Exception {
        server.createContext("/repositories/PRJ/catalog/pullrequests/201", exchange -> {
            Assertions.assertEquals("GET", exchange.getRequestMethod());
            Assertions.assertEquals("Bearer secret", firstHeader(exchange, "Authorization"));
            respond(exchange, 200, """
                    {
                      "id": 201,
                      "state": "MERGED",
                      "merge_commit": {
                        "hash": "abc123"
                      }
                    }
                    """);
        });
        server.start();

        PrState state = client.fetchPrState(
                new PrCoordinates("PRJ", "catalog", 201),
                "secret",
                "bitbucket-cloud",
                baseUrl(),
                "git-bot"
        );

        Assertions.assertNotNull(state);
        Assertions.assertTrue(state.merged());
        Assertions.assertTrue(state.closed());
        Assertions.assertEquals("abc123", state.mergeCommitSha());
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private RequestCapture capture(HttpExchange exchange) throws IOException {
        return new RequestCapture(
                exchange.getRequestMethod(),
                exchange.getRequestURI(),
                exchange.getRequestHeaders(),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
        );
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

    private record RequestCapture(String method, URI uri, com.sun.net.httpserver.Headers headers, String body) {
    }
}
