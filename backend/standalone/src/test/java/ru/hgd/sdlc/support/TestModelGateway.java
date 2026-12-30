package ru.hgd.sdlc.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** A private per-test HTTPS endpoint. The worker trusts only the temporary public certificate. */
public final class TestModelGateway implements AutoCloseable {
    private final HttpsServer server;

    private TestModelGateway(HttpsServer server) {
        this.server = server;
    }

    public static TestModelGateway start(Path directory, List<String> ids) throws Exception {
        var mapper = new ObjectMapper();
        var body = mapper.createObjectNode();
        var data = body.putArray("data");
        ids.forEach(id -> data.addObject().put("id", id));
        body.put("has_more", false);
        byte[] response = mapper.writeValueAsBytes(body);
        var server = startServer(directory);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        return new TestModelGateway(server);
    }

    public String baseUrl() {
        return "https://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private static HttpsServer startServer(Path directory) throws Exception {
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
}
