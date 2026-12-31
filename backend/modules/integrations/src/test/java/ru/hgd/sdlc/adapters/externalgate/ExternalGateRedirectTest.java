package ru.hgd.sdlc.adapters.externalgate;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpRequest;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class ExternalGateRedirectTest {
    private record Request(String method, String path, String token, String contentType, String body) {}

    private final JdkExternalHttpTransport transport = new JdkExternalHttpTransport(new ExternalGateProperties());
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        transport.shutdown();
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 307, 308})
    void movedPipelineReceivesTheSameAuthenticatedPost(int status) {
        server.createContext("/", exchange -> {
            if (requests.isEmpty()) {
                redirect(exchange, status, "/api/v4/projects/43/pipeline?ref=dev%2F1");
            } else {
                respond(exchange, 201, "{\"id\":71}");
            }
        });

        var response = trigger("/api/v4/projects/group%2Frepo/pipeline");

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(response.body()).isEqualTo("{\"id\":71}");
        assertThat(requests).containsExactly(
                new Request("POST", "/api/v4/projects/group%2Frepo/pipeline?label=a%2Bb%26c",
                        "token", "application/json", "payload"),
                new Request("POST", "/api/v4/projects/43/pipeline?label=a%2Bb%26c&ref=dev%2F1",
                        "token", "application/json", "payload"));
    }

    @Test
    void seeOtherRetrievesResultWithoutResendingTheTrigger() {
        server.createContext("/", exchange -> {
            if (requests.isEmpty()) redirect(exchange, 303, "pipelines/71");
            else respond(exchange, 200, "{\"id\":71}");
        });
        assertThat(trigger("/projects/42/pipeline").statusCode()).isEqualTo(200);
        assertThat(requests).containsExactly(
                new Request("POST", "/projects/42/pipeline?label=a%2Bb%26c", "token", "application/json", "payload"),
                new Request("GET", "/projects/42/pipelines/71", "token", null, ""));
    }

    @Test
    void stopsAfterExactlyOneRedirectEvenIfTheNextTargetIsValid() {
        server.createContext("/", exchange -> {
            switch (requests.size()) {
                case 0 -> redirect(exchange, 302, base + "/second");
                case 1 -> redirect(exchange, 307, "/third");
                default -> respond(exchange, 200, "unexpected");
            }
        });
        var response = get("/first");
        assertThat(response.statusCode()).isEqualTo(307);
        assertThat(response.headers().get("Location")).isEqualTo("/third");
        assertThat(requests).extracting(Request::path).containsExactly("/first", "/second");
    }

    @Test
    void queryOnlyRedirectKeepsTheOriginalPath() {
        server.createContext("/", exchange -> {
            if (requests.isEmpty()) redirect(exchange, 301, "?page=2");
            else respond(exchange, 200, "done");
        });
        assertThat(get("/poll/api/json?page=1").body()).isEqualTo("done");
        assertThat(requests).extracting(Request::path).containsExactly("/poll/api/json?page=1", "/poll/api/json?page=2");
    }

    @Test
    void refusedRedirectCannotSendCredentialsOrBodyToAnotherPort() throws IOException {
        var other = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        other.createContext("/", exchange -> respond(exchange, 200, "unexpected"));
        other.start();
        try {
            server.createContext("/", exchange -> redirect(exchange, 307,
                    "//127.0.0.1:" + other.getAddress().getPort() + "/elsewhere"));
            assertThat(post("/trigger").statusCode()).isEqualTo(307);
            assertThat(requests).extracting(Request::path).containsExactly("/trigger");
        } finally {
            other.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "http://[", "file:/other", "/trigger", "http://bad@localhost/other"})
    void missingMalformedOrSelfRedirectDoesNotReplayPost(String location) {
        server.createContext("/", exchange -> redirect(exchange, 308, location));
        assertThat(post("/trigger").statusCode()).isEqualTo(308);
        assertThat(requests).hasSize(1);
    }

    @Test
    void onlyStandardHttpToHttpsUpgradeMayChangeSchemeOrPort() {
        var request = new ExternalGateHttpRequest("GET", "http://ci.example/first", Map.of(), null);
        var upgrade = HttpHeaders.of(Map.of("Location", List.of("https://ci.example/next")), (n, v) -> true);
        assertThat(JdkExternalHttpTransport.redirectTarget(request, 302, upgrade))
                .isEqualTo(URI.create("https://ci.example/next"));

        for (String location : List.of("https://ci.example:8443/next", "https://other.example/next", "http://other.example/next")) {
            var headers = HttpHeaders.of(Map.of("Location", List.of(location)), (n, v) -> true);
            assertThat(JdkExternalHttpTransport.redirectTarget(request, 302, headers)).isNull();
        }
        var secure = new ExternalGateHttpRequest("GET", "https://ci.example/first", Map.of(), null);
        var downgrade = HttpHeaders.of(Map.of("Location", List.of("http://ci.example/next")), (n, v) -> true);
        assertThat(JdkExternalHttpTransport.redirectTarget(secure, 302, downgrade)).isNull();
    }

    private ExternalGateHttpResponse trigger(String path) {
        return transport.execute(new ExternalGateHttpRequest("POST", base + path + "?label=a%2Bb%26c",
                Map.of("PRIVATE-TOKEN", "token", "Content-Type", "application/json"), "payload",
                List.of(new RequestParameter("label", "a+b&c", RequestParameter.Location.QUERY))), Duration.ofSeconds(5));
    }

    private ExternalGateHttpResponse post(String path) {
        return transport.execute(new ExternalGateHttpRequest("POST", base + path,
                Map.of("PRIVATE-TOKEN", "token", "Content-Type", "application/json"), "payload"), Duration.ofSeconds(5));
    }

    private ExternalGateHttpResponse get(String path) {
        return transport.execute(new ExternalGateHttpRequest("GET", base + path,
                Map.of("PRIVATE-TOKEN", "token"), null), Duration.ofSeconds(5));
    }

    private void redirect(HttpExchange exchange, int status, String location) throws IOException {
        if (!location.isEmpty()) exchange.getResponseHeaders().add("Location", location);
        respond(exchange, status, "redirect");
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    headers.getFirst("PRIVATE-TOKEN"), headers.getFirst("Content-Type"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            var bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
