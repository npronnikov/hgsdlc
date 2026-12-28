package ru.hgd.sdlc.adapters.internal.worker;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(10)
class WorkerLogBodyTest {
    @Test
    void forwardsFirstBytesBeforeEofAndClosesAnIdleHttpBody() throws Exception {
        var release = new CountDownLatch(1);
        var flushed = new CountDownLatch(1);
        var worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        worker.createContext("/log", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write("first".getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush();
                release.await(6, SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        worker.start();
        try (var http = HttpClient.newHttpClient(); var calls = Executors.newVirtualThreadPerTaskExecutor()) {
            var uri = URI.create("http://127.0.0.1:" + worker.getAddress().getPort() + "/log");
            var response = http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofInputStream());
            var target = new ByteArrayOutputStream() {
                @Override public void flush() {

                    if (size() == 5) {
                        flushed.countDown();
                    }
                }
            };
            try (var body = new WorkerLogBody(response.body(), Duration.ofMillis(500))) {
                var transfer = calls.submit(() -> {
                    body.relayTo(target);
                    return null;
                });
                assertThat(flushed.await(3, SECONDS)).isTrue();
                assertThat(target.toString(StandardCharsets.UTF_8)).isEqualTo("first");
                assertThatThrownBy(() -> transfer.get(3, SECONDS)).hasCauseInstanceOf(IOException.class);
            }
        } finally {
            release.countDown();
            worker.stop(0);
        }
    }

    @Test
    void closesTheWorkerBodyWhenTheBrowserStopsReading() {
        var source = new ByteArrayInputStream(new byte[64 * 1024]) {
            boolean closed;
            @Override public void close() { closed = true; }
        };
        var client = new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException("client gone"); }
        };
        assertThatThrownBy(() -> {
            try (var body = new WorkerLogBody(source, Duration.ofSeconds(5))) {
                body.relayTo(client);
            }
        }).isInstanceOf(IOException.class).hasMessage("client gone");
        assertThat(source.closed).isTrue();
        assertThat(source.available()).isPositive();
    }
}
