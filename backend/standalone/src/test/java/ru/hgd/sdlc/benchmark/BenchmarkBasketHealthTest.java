package ru.hgd.sdlc.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkCaseOwnership;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceHealth;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

class BenchmarkBasketHealthTest {
    @Test
    void comparesManifestContentsAcrossDifferentJsonKeyOrders() {
        BenchmarkBasketService service = new BenchmarkBasketService(mock(JdbcTemplate.class), null, new ObjectMapper(),
                mock(BenchmarkCaseOwnership.class));
        var health = new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null,
                Map.of("repositories", Map.of("api", Map.of("base_sha", "base", "head_sha", "head")),
                        "source_run_uuid", "source"));

        assertNull(service.manifestChangeReason("""
                {"source_run_uuid":"source","repositories":{"api":{"head_sha":"head","base_sha":"base"}}}
                """, health));
        assertEquals("Source Run workspace contents changed since the manifest was saved",
                service.manifestChangeReason("""
                        {"source_run_uuid":"source","repositories":{"api":{"head_sha":"different","base_sha":"base"}}}
                        """, health));
        assertEquals("Stored Source Run manifest is invalid", service.manifestChangeReason("{", health));
        assertEquals("Source Run .hgsdlc directory is missing", service.manifestChangeReason("{}",
                new BenchmarkSourceHealth(Instant.now(), "UNAVAILABLE",
                        "Source Run .hgsdlc directory is missing", Map.of())));
    }
}
