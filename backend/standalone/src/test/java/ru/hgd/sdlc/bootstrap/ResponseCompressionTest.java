package ru.hgd.sdlc.bootstrap;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/**
 * Сжатие ответов настраивается на уровне контейнера, поэтому проверяется настоящим HTTP-запросом:
 * MockMvc его не видит. {@link HttpClient} не распаковывает gzip сам, заголовок и байты видны как есть.
 */
@SpringBootTest(classes = {HgdSdlcApplication.class, ResponseCompressionTest.PayloadController.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ResponseCompressionTest {

    private static final int PAYLOAD_BYTES = 16 * 1024;

    @LocalServerPort
    private int port;

    @Test
    void largeJsonIsCompressedWhenTheClientAcceptsGzip() throws Exception {
        HttpResponse<byte[]> response = get("/test-compression/json", "gzip");

        Assertions.assertEquals("gzip", response.headers().firstValue("Content-Encoding").orElse(null));
        Assertions.assertTrue(response.body().length < PAYLOAD_BYTES / 4, "compressed body is a fraction of the original");
        Assertions.assertEquals(PAYLOAD_BYTES, unpack(response.body()).length, "decompresses to the original payload");
    }

    @Test
    void jsonIsSentAsIsWhenTheClientDoesNotAcceptGzip() throws Exception {
        HttpResponse<byte[]> response = get("/test-compression/json", "identity");

        Assertions.assertTrue(response.headers().firstValue("Content-Encoding").isEmpty());
        Assertions.assertEquals(PAYLOAD_BYTES, response.body().length);
    }

    @Test
    void streamsAreNotCompressedEvenWhenTheClientAcceptsGzip() throws Exception {
        HttpResponse<byte[]> response = get("/test-compression/stream", "gzip");

        Assertions.assertTrue(response.headers().firstValue("Content-Encoding").isEmpty(), "a stream is read as it arrives");
        Assertions.assertEquals(MediaType.TEXT_EVENT_STREAM_VALUE, response.headers().firstValue("Content-Type").orElse(null));
        Assertions.assertEquals(PAYLOAD_BYTES, response.body().length, "the whole stream arrived");
    }

    private HttpResponse<byte[]> get(String path, String encoding) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newHttpClient();
        // Эндпоинты закрыты авторизацией, как и весь API
        HttpResponse<String> login = client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"test\",\"password\":\"test\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        String token = JsonPath.read(login.body(), "$.data.token");
        return client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Accept-Encoding", encoding)
                        .header("Authorization", "Bearer " + token)
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static byte[] unpack(byte[] gzip) throws IOException {
        try (GZIPInputStream stream = new GZIPInputStream(new java.io.ByteArrayInputStream(gzip))) {
            return stream.readAllBytes();
        }
    }

    /** Ответы только для этого теста: достаточно большие, чтобы пройти порог сжатия. */
    @RestController
    static class PayloadController {

        @GetMapping(value = "/test-compression/json", produces = MediaType.APPLICATION_JSON_VALUE)
        ResponseEntity<String> json() {
            return ResponseEntity.ok("\"" + "a".repeat(PAYLOAD_BYTES - 2) + "\"");
        }

        @GetMapping("/test-compression/stream")
        ResponseEntity<StreamingResponseBody> stream() {
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_EVENT_STREAM)
                    .body(output -> {
                        for (int written = 0; written < PAYLOAD_BYTES; written += 1024) {
                            output.write(("data: " + "b".repeat(1016) + "\n\n").getBytes(StandardCharsets.UTF_8));
                        }
                    });
        }
    }
}
