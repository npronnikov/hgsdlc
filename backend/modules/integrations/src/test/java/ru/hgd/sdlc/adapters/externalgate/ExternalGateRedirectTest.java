package ru.hgd.sdlc.adapters.externalgate;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.model.RequestParameter;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpRequest;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderExecutionState;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort.ExternalGateTransportException;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

        var response = post("/api/v4/projects/group%2Frepo/pipeline");

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(response.body()).isEqualTo("{\"id\":71}");
        assertThat(requests).containsExactly(
                new Request("POST", "/api/v4/projects/group%2Frepo/pipeline", "token", "application/json", "payload"),
                new Request("POST", "/api/v4/projects/43/pipeline?ref=dev%2F1", "token", "application/json", "payload"));
    }

    @Test
    void seeOtherRetrievesResultWithoutResendingTheTrigger() {
        server.createContext("/", exchange -> {
            if (requests.isEmpty()) redirect(exchange, 303, "pipelines/71");
            else respond(exchange, 200, "{\"id\":71}");
        });
        assertThat(post("/projects/42/pipeline").statusCode()).isEqualTo(200);
        assertThat(requests).containsExactly(
                new Request("POST", "/projects/42/pipeline", "token", "application/json", "payload"),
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
    void explicitDefaultPortDoesNotReplayPostAfterRestoringConfiguredQuery() {
        var request = new ExternalGateHttpRequest("POST", "https://ci/trigger?branch=a", Map.of(), "",
                List.of(new RequestParameter("branch", "a", RequestParameter.Location.QUERY)));
        var headers = HttpHeaders.of(Map.of("Location", List.of("https://ci:443/trigger")), (n, v) -> true);
        assertThat(JdkExternalHttpTransport.redirectTarget(request, 307, headers)).isNull();
    }

    @Test
    void escapedUnicodeLocationDoesNotReplayTheSamePost() {
        String encoded = "/job/%D1%82%D0%B5%D1%81%D1%82/buildWithParameters";
        server.createContext("/", exchange -> redirect(exchange, 307, encoded));
        assertThat(post("/job/тест/buildWithParameters").statusCode()).isEqualTo(307);
        assertThat(requests).containsExactly(new Request("POST", encoded, "token", "application/json", "payload"));
    }

    @Test
    void selfRedirectIgnoresHexCaseOnlyInsideEscapes() {
        var request = new ExternalGateHttpRequest("POST", "https://ci/group%2Frepo?ref=a%2Bb", Map.of(), "");
        for (String location : List.of("/group%2frepo?ref=a%2bb", "https://ci:443/group%2frepo?ref=a%2bb")) {
            var headers = HttpHeaders.of(Map.of("Location", List.of(location)), (n, v) -> true);
            assertThat(JdkExternalHttpTransport.redirectTarget(request, 307, headers)).isNull();
        }
        for (String location : List.of("/Group%2Frepo?ref=a%2Bb", "/group/repo?ref=a%2Bb", "/group%2Frepo?ref=A%2Bb")) {
            var headers = HttpHeaders.of(Map.of("Location", List.of(location)), (n, v) -> true);
            assertThat(JdkExternalHttpTransport.redirectTarget(request, 307, headers)).isNotNull();
        }
    }

    @Test
    void seeOtherCanReadTheSamePathWithoutReplayingPost() {
        server.createContext("/", exchange -> {
            if (requests.isEmpty()) redirect(exchange, 303, "/trigger");
            else respond(exchange, 404, "gone");
        });
        var response = post("/trigger");
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.followedSeeOther()).isTrue();
        assertThat(requests).extracting(Request::method).containsExactly("POST", "GET");
    }

    @Test
    void connectionRefusedAfterRedirectDoesNotPermitRetry() throws IOException {
        // Закрываем слушающий сокет до отправки Location, чтобы второй запрос получил отказ соединения.
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(5000);
            var request = new ExternalGateHttpRequest("POST", "http://127.0.0.1:" + listener.getLocalPort()
                    + "/trigger", Map.of(), "");
            var result = CompletableFuture.supplyAsync(() -> transport.execute(request, Duration.ofSeconds(5)));
            try (var connection = listener.accept()) {
                listener.close();
                connection.setSoTimeout(5000);
                var input = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
                while (!input.readLine().isEmpty()) { /* read through end of headers */ }
                connection.getOutputStream().write(("HTTP/1.1 307 Temporary Redirect\r\n"
                        + "Location: /next\r\nConnection: close\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            }
            assertThatThrownBy(result::join).cause().isInstanceOfSatisfying(ExternalGateTransportException.class, failure -> {
                assertThat(failure.getMessage()).startsWith("connection failed");
                assertThat(failure.isRequestPossiblySent()).isTrue();
            });
        }
    }

    @Test
    void redirectedPostExceedingUrlLimitIsNotSent() {
        server.createContext("/", exchange -> redirect(exchange, 307, "/moved?" + "x".repeat(8150)));
        var request = new ExternalGateHttpRequest("POST", base + "/trigger?branch=feature%2F1234567890", Map.of(), "",
                List.of(new RequestParameter("branch", "feature/1234567890", RequestParameter.Location.QUERY)));
        assertThat(transport.execute(request, Duration.ofSeconds(5)).statusCode()).isEqualTo(307);
        assertThat(requests).hasSize(1);
    }

    @Test
    void redirectQueryCannotOverrideJenkinsFormFieldsEvenWithNoOriginalQuery() {
        var jenkins = new JenkinsExternalGateProvider();
        var config = jenkins.parseAndValidate("""
                connection: {baseUrl: %s, username: svc}
                job: {path: test, parameters: {ENV: preview}}
                """.formatted(base));
        server.createContext("/", exchange -> {
            if (requests.isEmpty()) redirect(exchange, 307, "/moved?ENV=prod&%42RANCH=main&trace=a%2Bb");
            else respond(exchange, 201, "");
        });
        var trigger = jenkins.buildTriggerRequest(config, "fixture", new ExternalGateProviderPort.TriggerContext(
                null, ExternalGateCompletionMode.POLLING, null, null,
                List.of(new RequestParameter("BRANCH", "run/1", RequestParameter.Location.BODY))));
        assertThat(transport.execute(trigger, Duration.ofSeconds(5)).statusCode()).isEqualTo(201);
        assertThat(requests).extracting(Request::path).containsExactly("/job/test/buildWithParameters", "/moved?trace=a%2Bb");
        assertThat(requests).extracting(Request::body).containsOnly("ENV=preview&BRANCH=run%2F1");
    }

    @Test
    void jenkinsCanRedirectDirectlyToTheQueueItem() {
        var jenkins = new JenkinsExternalGateProvider();
        var config = jenkins.parseAndValidate("""
                connection: {baseUrl: %s, username: svc}
                job: {path: test}
                """.formatted(base));
        server.createContext("/", exchange -> {
            if (requests.isEmpty()) redirect(exchange, 303, "/queue/item/7/?trace=abc");
            else respond(exchange, 200, "queued");
        });
        var trigger = jenkins.buildTriggerRequest(config, "fixture", new ExternalGateProviderPort.TriggerContext(
                null, ExternalGateCompletionMode.POLLING, null, null,
                List.of(new RequestParameter("BRANCH", "run/1", RequestParameter.Location.QUERY))));
        var queued = jenkins.parseTriggerResponse(config, transport.execute(trigger, Duration.ofSeconds(5)));
        assertThat(queued.queueUrl()).isEqualTo(base + "/queue/item/7/");
        assertThat(requests).extracting(Request::method).containsExactly("POST", "GET");
        assertThat(requests.getLast().path()).isEqualTo("/queue/item/7/?trace=abc");
    }

    @Test
    void jenkinsFollowsOneRedirectPerRequestAndPollsThroughTheConfiguredProxy() {
        var jenkins = new JenkinsExternalGateProvider();
        var config = jenkins.parseAndValidate("""
                connection: {baseUrl: %s/ci, username: svc}
                job: {path: test}
                """.formatted(base));
        server.createContext("/", exchange -> {
            switch (exchange.getRequestURI().getPath()) {
                case "/ci/job/test/buildWithParameters" -> redirect(exchange, 307, "buildWithParameters/?trace=on&%42RANCH=stale");
                case "/ci/job/test/buildWithParameters/" -> redirect(exchange, 201, "/queue/item/7/");
                case "/ci/queue/item/7/api/json" -> redirect(exchange, 302, "/ci/queue/status/7");
                case "/ci/queue/status/7" -> respond(exchange, 200, """
                        {"executable":{"number":19,"url":"http://internal:8080/job/test/19/"}}
                        """);
                case "/ci/job/test/19/api/json" -> respond(exchange, 200, """
                        {"number":19,"building":false,"result":"SUCCESS"}
                        """);
                default -> respond(exchange, 404, "unexpected");
            }
        });
        var trigger = jenkins.buildTriggerRequest(config, "fixture", new ExternalGateProviderPort.TriggerContext(
                null, ExternalGateCompletionMode.POLLING, null, null,
                List.of(new RequestParameter("BRANCH", "run/1", RequestParameter.Location.QUERY),
                        new RequestParameter("LABEL", "a+b&c", RequestParameter.Location.QUERY))));
        var queued = jenkins.parseTriggerResponse(config, transport.execute(trigger, Duration.ofSeconds(5)));
        assertThat(queued.queueUrl()).isEqualTo(base + "/ci/queue/item/7/");
        var poll = jenkins.buildPollRequest(config, new ProviderExecutionState("QUEUE", queued.queueUrl()), "fixture");
        var pending = (ExternalGateProviderPort.PollPending) jenkins.parsePollResponse(config,
                transport.execute(poll, Duration.ofSeconds(5)));
        var build = jenkins.buildPollRequest(config, new ProviderExecutionState(pending.phase(), pending.locator()), "fixture");
        var terminal = (ExternalGateProviderPort.PollTerminal) jenkins.parsePollResponse(config,
                transport.execute(build, Duration.ofSeconds(5)));
        assertThat(terminal.terminal().outcome()).isEqualTo(ExternalGateProviderPort.GateOutcome.SUCCESS);
        assertThat(requests).extracting(Request::path).containsExactly(
                "/ci/job/test/buildWithParameters?BRANCH=run%2F1&LABEL=a%2Bb%26c",
                "/ci/job/test/buildWithParameters/?BRANCH=run%2F1&LABEL=a%2Bb%26c&trace=on",
                "/ci/queue/item/7/api/json", "/ci/queue/status/7",
                "/ci/job/test/19/api/json?tree=number,url,building,result");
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
