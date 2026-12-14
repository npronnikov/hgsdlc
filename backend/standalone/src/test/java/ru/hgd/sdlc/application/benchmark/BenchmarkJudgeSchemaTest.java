package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BenchmarkJudgeSchemaTest {
    private final BenchmarkJudgeDefaults defaults = new BenchmarkJudgeDefaults(new ObjectMapper());

    @ParameterizedTest
    @ValueSource(strings = {"https://example.invalid/schema", "http://127.0.0.1/schema", "file:///tmp/schema",
            "jar:file:///tmp/schema.jar!/schema", "classpath:secret", "other.json", "//example.invalid/schema"})
    void rejectsExternalReferencesAtAnySchemaDepth(String reference) {
        String extra = "{\"properties\":{\"extra\":{\"items\":{\"anyOf\":[{\"$ref\":\"" + reference + "\"}]}}}}";
        assertThrows(ValidationException.class, () -> defaults.schema(extra));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"not-a-type\"}", "{\"type\":123}", "{\"pattern\":\"[\"}",
            "{\"required\":123}", "{\"$ref\":\"#/$defs/missing\"}", "{\"minimum\":\"bad\"}",
            "{\"$id\":\"https://example.invalid/base\"}", "{\"$dynamicRef\":\"other.json\"}"})
    void rejectsInvalidNestedSchemasBeforeLaunch(String schema) {
        assertThrows(ValidationException.class, () -> defaults.schema("{\"properties\":{\"extra\":" + schema + "}}"));
    }

    @Test
    void preservesInternalReferencesAndDoesNotInspectLiteralDataAsSchemas() {
        assertNotNull(BenchmarkJudgeSchema.compile(BenchmarkJudgeDefaults.CORE_SCHEMA));
        assertNotNull(defaults.schema("{\"properties\":{\"extra\":{\"$ref\":\"#/$defs/metrics\"}}}"));
        assertNotNull(defaults.schema("{\"properties\":{\"extra\":{\"const\":{\"$ref\":\"literal data\",\"$id\":\"data\"}}}}"));
    }

    @Test
    void neitherSavingNorValidatingPreviouslyStoredSchemaMakesHttpRequests() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/schema", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, 2);
            try (var out = exchange.getResponseBody()) { out.write("{}".getBytes()); }
        });
        server.start();
        try {
            String ref = "http://127.0.0.1:" + server.getAddress().getPort() + "/schema";
            String addition = "{\"properties\":{\"extra\":{\"$ref\":\"" + ref + "\"}}}";
            assertThrows(ValidationException.class, () -> defaults.schema(addition));
            var judge = new BenchmarkJudgeService(null, new ObjectMapper(), null, null, null, null, null, null, null);
            assertThrows(ValidationException.class, () -> judge.validate(addition, new ObjectMapper().readTree("{\"extra\":1}")));
            assertEquals(0, requests.get());
        } finally { server.stop(0); }
    }
}
