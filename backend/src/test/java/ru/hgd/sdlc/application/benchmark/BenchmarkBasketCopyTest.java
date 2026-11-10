package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BenchmarkBasketCopyTest {
    @Test
    void editingCopiesCasesWithoutChangingTheSavedBenchmarkBasket() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:benchmark-basket-copy-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                "sa", ""));
        jdbc.execute("""
                CREATE TABLE benchmark_baskets(id UUID PRIMARY KEY, project_id UUID NOT NULL,
                    reference_flow VARCHAR(255) NOT NULL, repository_aliases_json CLOB NOT NULL,
                    created_by VARCHAR(128) NOT NULL, created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    updated_at TIMESTAMP WITH TIME ZONE NOT NULL, resource_version BIGINT NOT NULL DEFAULT 0)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_basket_cases(id UUID PRIMARY KEY, basket_id UUID NOT NULL,
                    source_run_id UUID, source_run_uuid UUID NOT NULL, source_snapshot_hash VARCHAR(64) NOT NULL,
                    source_manifest_json CLOB NOT NULL, feature_request CLOB NOT NULL,
                    checked_at TIMESTAMP WITH TIME ZONE NOT NULL, health_status VARCHAR(32) NOT NULL,
                    health_reason CLOB, created_at TIMESTAMP WITH TIME ZONE NOT NULL)
                """);
        jdbc.execute("CREATE TABLE benchmarks(id UUID PRIMARY KEY, basket_id UUID NOT NULL UNIQUE)");
        UUID projectId = UUID.randomUUID();
        UUID basketId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,created_by,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
                basketId, projectId, "reference@1", "[\"api\"]", "actor", now, now);
        jdbc.update("INSERT INTO benchmark_basket_cases(id,basket_id,source_run_id,source_run_uuid,source_snapshot_hash,source_manifest_json,feature_request,checked_at,health_status,created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                caseId, basketId, sourceId, sourceId, "hash", "{}", "Feature", now, "HEALTHY", now);
        jdbc.update("INSERT INTO benchmarks(id,basket_id) VALUES(?,?)", UUID.randomUUID(), basketId);

        BenchmarkBasketService service = new BenchmarkBasketService(jdbc, null, null, null, new ObjectMapper());
        var copy = service.copy(basketId, "actor");
        assertNotEquals(basketId, copy.id());
        assertEquals(sourceId, copy.cases().getFirst().sourceRunId());
        assertThrows(ConflictException.class, () -> service.removeCase(basketId, caseId));
        assertEquals(1, service.get(basketId).cases().size());
        assertEquals(0, service.removeCase(copy.id(), copy.cases().getFirst().id()).cases().size());
    }
}
