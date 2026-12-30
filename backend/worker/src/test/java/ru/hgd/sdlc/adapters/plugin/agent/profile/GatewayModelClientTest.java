package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatewayModelClientTest {
    @TempDir static Path root;
    private static HttpsServer server;
    private static String base;
    private static final List<String> requests = new CopyOnWriteArrayList<>();
    private static int status;
    private static String body;

    static HttpsServer startServer(Path directory) throws Exception {
        var file = directory.resolve("fixture.p12");
        var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        var process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "fixture", "-keyalg", "EC",
                "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1,dns:localhost",
                "-keystore", file.toString(), "-storetype", "PKCS12", "-storepass", "test-only").start();
        if (!process.waitFor(15, TimeUnit.SECONDS) || process.exitValue() != 0) throw new AssertionError("keytool");
        var store = KeyStore.getInstance(file.toFile(), "test-only".toCharArray());
        var pem = Base64.getMimeEncoder().encodeToString(store.getCertificate("fixture").getEncoded());
        Files.writeString(directory.resolve("ca.pem"), "-----BEGIN CERTIFICATE-----\n" + pem + "\n-----END CERTIFICATE-----\n");
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, "test-only".toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        var https = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        https.setHttpsConfigurator(new HttpsConfigurator(context));
        return https;
    }

    @BeforeAll
    static void start() throws Exception {
        server = startServer(root);
        server.createContext("/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                requests.add(exchange.getRequestURI() + " " + headers.getFirst("Authorization") + " "
                        + headers.getFirst("x-api-key") + " " + headers.getFirst("anthropic-version"));
                String content = exchange.getRequestURI().getQuery() == null ? body : "{\"data\":[{\"id\":\"last\"}]}";
                if (body.contains("cycle")) content = body;
                if (status == 302) exchange.getResponseHeaders().set("Location", "/redirect");
                byte[] bytes = content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                if ("stall".equals(content)) {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        base = "https://127.0.0.1:" + server.getAddress().getPort();
        Files.writeString(root.resolve("key"), "fixture-chosen");
    }

    @AfterAll
    static void stop() {
        if (server != null) server.stop(0);
    }

    private AgentModelCatalog load(String agent, String prefix, int code, String json, boolean trusted) throws Exception {
        status = code;
        body = json;
        requests.clear();
        var profile = Files.writeString(root.resolve("profile.yaml"), agent + ":\n  connection:\n    baseUrl: " + base
                + prefix + "\n    apiKeyFile: key\n    defaultModel: GLM-5.2\n" + (trusted ? "    caFile: ca.pem" : ""));
        var connection = AgentProfileLoader.load(profile.toString(), "profile", true).connection(agent);
        var client = json.equals("stall") ? new GatewayModelClient(java.time.Duration.ofSeconds(1))
                : new GatewayModelClient();
        return client.load(agent, connection);
    }

    @ParameterizedTest
    @CsvSource({"qwen,/api/anthropic/,/api/anthropic/v1/models", "gigacode,/api/anthropic/v1,/api/anthropic/v1/models",
            "claude,/api/anthropic,/api/anthropic/v1/models", "codex,/openai/v1,/openai/v1/models"})
    void usesCorrectRouteAndOnlyAgentCredentials(String agent, String prefix, String route) throws Exception {
        var catalog = load(agent, prefix, 200,
                """
                {"data":[{"id":"glm-4.7"},{"id":"glm-5.2"},{"id":"glm-5.2"},{"id":""}],"has_more":false}
                """, true);
        assertThat(catalog.ids()).containsExactly("glm-4.7", "glm-5.2");
        assertThat(catalog.initialModel()).isEqualTo("glm-5.2");
        assertThat(requests).containsExactly(route + (agent.equals("claude")
                ? " null fixture-chosen 2023-06-01" : " Bearer fixture-chosen null null"));
    }

    @Test
    void pagesWithEncodedCursorAndRejectsLoops() throws Exception {
        String page = "{\"data\":[{\"id\":\"start\"}],\"has_more\":true,\"last_id\":\"a/b\"}";
        assertThat(load("claude", "/v1", 200, page, true).ids()).containsExactly("start", "last");
        assertThat(requests.getLast()).startsWith("/v1/models?after_id=a%2Fb ");
        assertThatThrownBy(() -> load("codex", "/v1", 200, page.replace("a/b", "cycle"), true))
                .hasMessageContaining("CATALOG");
        assertThat(requests).hasSize(2);
    }

    @Test
    void preservesAllThirteenModelsInOrder() throws Exception {
        var ids = IntStream.range(0, 13).mapToObj(index -> "m" + index).toList();
        var json = ids.stream().map(id -> "{\"id\":\"" + id + "\"}").collect(Collectors.joining(","));
        assertThat(load("qwen", "", 200, "{\"data\":[" + json + "]}", true).ids()).isEqualTo(ids);
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 405})
    void fallsBackOnlyForUnsupportedCatalog(int code) throws Exception {
        assertThat(load("qwen", "", code, "ignored", true).ids()).containsExactly("GLM-5.2");
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 401, 403, 429, 500, 503})
    void rejectsGatewayFailureWithoutLeakingOrRedirecting(int code) {
        assertThatThrownBy(() -> load("qwen", "", code, "marker", true)).hasMessageNotContaining("marker").hasMessageNotContaining("fixture-chosen");
        assertThat(requests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"error\":\"marker\"}", "{\"data\":[]}", "{\"data\":[{\"id\":42}]}", "marker"})
    void rejectsMalformedResponse(String json) {
        assertThatThrownBy(() -> load("qwen", "", 200, json, true))
                .hasMessageContaining("CATALOG").hasMessageNotContaining("marker").hasNoCause();
    }

    @Test
    void rejectsUntrustedCertificateBeforeSendingCredentials() {
        assertThatThrownBy(() -> load("qwen", "", 200, "{\"data\":[{\"id\":\"a\"}]}", false))
                .hasMessageContaining("CATALOG").hasNoCause();
        assertThat(requests).isEmpty();
    }

    @Test
    void rejectsOversizeBodyAndSlowPayloadAfterHeaders() {
        assertThatThrownBy(() -> load("qwen", "", 200, " ".repeat(2 * 1024 * 1024) + "{\"data\":[{\"id\":\"a\"}]}", true))
                .hasMessageContaining("CATALOG").hasNoCause();
        assertThatThrownBy(() -> load("qwen", "", 200, "stall", true))
                .hasMessageContaining("TIMEOUT").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a[high]", "b]", "x\u007f", "x\\u0000"})
    void rejectsModelIdsThatCollideWithCodexEffortSyntaxOrToml(String id) {
        assertThatThrownBy(() -> load("codex", "", 200, "{\"data\":[{\"id\":\"" + id + "\"}]}", true))
                .hasMessageContaining("CATALOG").hasNoCause();
    }
}
