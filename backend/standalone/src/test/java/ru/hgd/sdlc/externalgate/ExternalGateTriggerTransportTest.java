package ru.hgd.sdlc.externalgate;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.externalgate.JdkExternalHttpTransport;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort.ExternalGateTransportException;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Сквозной разбор trigger-ответа через настоящий JDK-транспорт: Location из
 * реального HTTP-ответа должен доехать до провайдера (регрессия e2e, где 201
 * парсился как INVALID_RESPONSE). Здесь же — потолок чтения тела ответа.
 */
class ExternalGateTriggerTransportTest {

    @Test
    void invalidRequestNeverLeaksQueryOrHeaderValuesThroughExceptionCauses() {
        var transport = new JdkExternalHttpTransport(new ExternalGateProperties());
        var request = new ExternalGateProviderPort.ExternalGateHttpRequest("POST",
                "http://localhost/job/test/buildWithParameters?CUSTOM=private-query-value",
                Map.of("X-Custom", "private-header\r\ninvalid"), "");
        assertThatThrownBy(() -> transport.execute(request, Duration.ofSeconds(1)))
                .isInstanceOf(ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort.ExternalGateTransportException.class)
                .hasMessageContaining("<redacted>")
                .hasMessageNotContaining("private-query-value")
                .hasMessageNotContaining("private-header")
                .hasNoCause();
    }

    @Test
    void jdk202WithLocationHeaderIsAccepted() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/job/e2e/job/gate-job/buildWithParameters", exchange -> {
            byte[] body = "".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/queue/item/1/");
            exchange.sendResponseHeaders(201, body.length == 0 ? -1 : body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();
        try {
            JenkinsExternalGateProvider provider = new JenkinsExternalGateProvider();
            var config = provider.parseAndValidate("""
                    connection:
                      baseUrl: http://127.0.0.1:%d
                      username: svc
                      crumb: off
                    job:
                      path: e2e/gate-job
                    """.formatted(port));
            JdkExternalHttpTransport transport = new JdkExternalHttpTransport(new ExternalGateProperties());
            var request = provider.buildTriggerRequest(config, "token",
                    new ExternalGateProviderPort.TriggerContext(
                            null, ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.POLLING, null,
                            new ExternalGateProviderPort.RunContextParams(null, "main", Map.of())));
            ExternalGateProviderPort.ExternalGateHttpResponse response =
                    transport.execute(request, Duration.ofSeconds(5));

            ExternalGateProviderPort.TriggerOutcome outcome = provider.parseTriggerResponse(config, response);
            assertThat(outcome.accepted()).as("201 + Location должен приниматься; error=%s msg=%s headers=%s",
                    outcome.errorCode(), outcome.errorMessage(), response.headers()).isTrue();
            assertThat(outcome.queueUrl()).contains("/queue/item/1/");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void interruptAfterServerReceivesTriggerRemainsPossiblySent() throws Exception {
        var received = new CompletableFuture<String>();
        var releaseResponse = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/trigger", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                received.complete(exchange.getRequestMethod() + " " + body);
                try {
                    releaseResponse.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        record Outcome(ExternalGateTransportException failure, boolean interrupted) {}
        var transport = new JdkExternalHttpTransport(new ExternalGateProperties());
        var request = new ExternalGateProviderPort.ExternalGateHttpRequest("POST",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/trigger", Map.of(), "trigger-body");
        var outcome = new FutureTask<Outcome>(() -> {
            try {
                transport.execute(request, Duration.ofSeconds(30));
                throw new AssertionError("Expected the interrupted send to fail");
            } catch (ExternalGateTransportException failure) {
                return new Outcome(failure, Thread.currentThread().isInterrupted());
            }
        });
        var sender = Thread.ofVirtual().unstarted(outcome);
        server.start();
        try {
            sender.start();
            assertThat(received.get(5, TimeUnit.SECONDS)).isEqualTo("POST trigger-body");
            sender.interrupt();
            var result = outcome.get(5, TimeUnit.SECONDS);
            assertThat(result.interrupted()).isTrue();
            assertThat(result.failure().isRequestPossiblySent()).isTrue();
        } finally {
            releaseResponse.countDown();
            sender.interrupt();
            sender.join(Duration.ofSeconds(5));
            server.stop(0);
        }
    }

    @Test
    void oversizedResponseBodyIsCappedNotBuffered() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/job/x/job/y/logText/progressiveText", exchange -> {
            // «Зависший» Jenkins отдаёт бесконечный console-tail: транспорт обязан
            // отрезать по потолку, а не буферизовать весь поток в heap
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                byte[] chunk = new byte[64 * 1024];
                java.util.Arrays.fill(chunk, (byte) 'x');
                for (int i = 0; i < 64; i++) {
                    out.write(chunk);
                }
            }
        });
        server.start();
        int port = server.getAddress().getPort();
        try {
            ExternalGateProperties properties = new ExternalGateProperties();
            properties.setMaxResponseBytes(256 * 1024);
            JdkExternalHttpTransport transport = new JdkExternalHttpTransport(properties);
            ExternalGateProviderPort.ExternalGateHttpResponse response = transport.execute(
                    new ExternalGateProviderPort.ExternalGateHttpRequest(
                            "GET", "http://127.0.0.1:" + port + "/job/x/job/y/logText/progressiveText?start=0",
                            Map.of(), null),
                    Duration.ofSeconds(10));
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body().length()).isLessThanOrEqualTo(256 * 1024 + 32);
            assertThat(response.body()).endsWith("…[truncated]");
        } finally {
            server.stop(0);
        }
    }
}
