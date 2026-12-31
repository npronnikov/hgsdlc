package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class GatewayModelClient {
    private static final Logger log = LoggerFactory.getLogger(GatewayModelClient.class);
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PAGES = 32;
    private final Duration timeout;

    public GatewayModelClient() {
        this(Duration.ofSeconds(10));
    }

    GatewayModelClient(Duration timeout) {
        this.timeout = timeout;
    }

    public AgentModelCatalog load(String agent, AgentConnection connection) {
        String route = connection.baseUrl();
        if (!"codex".equals(agent) && !route.endsWith("/v1")) route += "/v1";
        route += "/models";
        String key = connection.apiKey();
        var ids = new ArrayList<String>();
        var cursors = new HashSet<String>();
        long deadline = System.nanoTime() + timeout.toNanos();
        try (var client = client(connection)) {
            String url = route;
            int remaining = MAX_BYTES;
            for (int page = 0; page < MAX_PAGES; page++) {
                long nanos = deadline - System.nanoTime();
                if (nanos <= 0) throw invalid();
                var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofNanos(nanos))
                        .header("Accept", "application/json");
                if ("claude".equals(agent)) {
                    request.header("x-api-key", key).header("anthropic-version", "2023-06-01");
                } else {
                    request.header("Authorization", "Bearer " + key);
                }
                int limit = remaining;
                // HttpRequest.timeout in JDK 21 may expire only until the response headers arrive.
                var pending = client.sendAsync(request.build(), info -> HttpResponse.BodySubscribers.fromSubscriber(
                        new LimitedBody(limit), body -> body.bytes.toByteArray()));
                HttpResponse<byte[]> response;
                try {
                    response = pending.get(nanos, TimeUnit.NANOSECONDS);
                } finally {
                    if (!pending.isDone()) pending.cancel(true);
                }
                int code = response.statusCode();
                if (page == 0 && (code == 404 || code == 405)) {
                    log.warn("Gateway catalog unavailable for {} (HTTP {}), using only the configured model", agent, code);
                    return new AgentModelCatalog(List.of(connection.defaultModel()), connection.defaultModel());
                }
                if (code != 200) throw new IllegalArgumentException("AGENT_CATALOG_HTTP_" + code);
                remaining -= response.body().length;
                var json = JSON.readTree(response.body());
                if (json == null || json.has("error") || !json.path("data").isArray()) throw invalid();
                for (var entry : json.path("data")) {
                    if (!entry.path("id").isTextual()) throw invalid();
                    String id = entry.path("id").textValue();
                    if (!AgentModelCatalog.validId(agent, id)) throw invalid();
                    ids.add(id);
                }
                String cursor = cursor(json);
                if (cursor == null) return AgentModelCatalog.select(ids, connection.defaultModel());
                if (!cursors.add(cursor)) throw invalid();
                String parameter = "codex".equals(agent) ? "after" : "after_id";
                url = route + "?" + parameter + "=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
            }
            throw invalid();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("AGENT_CATALOG_INTERRUPTED");
        } catch (TimeoutException ignored) {
            throw new IllegalStateException("AGENT_CATALOG_TIMEOUT");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof java.net.http.HttpTimeoutException) {
                throw new IllegalStateException("AGENT_CATALOG_TIMEOUT");
            }
            throw new IllegalStateException("AGENT_CATALOG_UNAVAILABLE");
        } catch (IOException | GeneralSecurityException ignored) {
            // HTTP and JSON exceptions may contain credentials, private URLs or response text.
            throw new IllegalStateException("AGENT_CATALOG_UNAVAILABLE");
        }
    }

    private static String cursor(JsonNode page) {
        if (!page.has("has_more")) return null;
        if (!page.path("has_more").isBoolean()) throw invalid();
        if (!page.path("has_more").booleanValue()) return null;
        var last = page.path("last_id").textValue();
        if (last == null || last.isBlank()) throw invalid();
        return last;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("AGENT_CATALOG_INVALID");
    }

    private HttpClient client(AgentConnection connection) throws GeneralSecurityException, IOException {
        var builder = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER);
        if (connection.caFile() != null) {
            var store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            int index = 0;
            for (var cert : connection.certificates()) store.setCertificateEntry("gateway-" + index++, cert);
            var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(store);
            var context = SSLContext.getInstance("TLS");
            context.init(null, factory.getTrustManagers(), null);
            builder.sslContext(context);
        }
        return builder.build();
    }

    // Keep the request timeout active until the last byte, including for chunked responses.
    private static final class LimitedBody implements Flow.Subscriber<List<ByteBuffer>> {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final int limit;
        private Flow.Subscription subscription;

        LimitedBody(int limit) {
            this.limit = limit;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > limit - bytes.size()) {
                    subscription.cancel();
                    throw invalid();
                }
                var block = new byte[buffer.remaining()];
                buffer.get(block);
                bytes.writeBytes(block);
            }
        }

        @Override
        public void onError(Throwable error) {
            // BodySubscribers.fromSubscriber propagates errors to the caller.
        }

        @Override
        public void onComplete() {
            // Success is handled by the body finisher.
        }
    }
}
