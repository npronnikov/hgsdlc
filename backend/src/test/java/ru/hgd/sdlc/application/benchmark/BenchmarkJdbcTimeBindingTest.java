package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkJdbcTimeBindingTest {
    @Test
    void basketAndScheduledQueriesUseJdbcTimestamps() {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        ObjectMapper json = new ObjectMapper();

        new BenchmarkBasketService(jdbc, null, null, null, json)
                .create(UUID.randomUUID(), "reference@1", List.of("api"), "operator");
        new BenchmarkDispatcher(jdbc, null, null, null, null, null, null, null, null, null, json)
                .tick();
        new BenchmarkEvidenceService(jdbc, null, null, null, null, json, null)
                .collectPending();
        new BenchmarkJudgeService(jdbc, json, null, org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort.class), null, null, null, null, null)
                .judgePending();

        assertFalse(jdbc.calls.stream().flatMap(call -> List.of(call.args()).stream())
                .anyMatch(Instant.class::isInstance));
        assertTrue(jdbc.calls.stream().anyMatch(call -> call.sql().contains("INSERT INTO benchmark_baskets")
                && List.of(call.args()).stream().filter(Timestamp.class::isInstance).count() == 2));
        assertTrue(jdbc.calls.stream().filter(call -> call.sql().contains("dispatch_lease_until")
                && call.sql().contains("< ?")).count() >= 3);
        assertTrue(jdbc.calls.stream().filter(call -> call.sql().contains("dispatch_lease_until")
                && call.sql().contains("< ?")).allMatch(call -> List.of(call.args()).stream()
                .anyMatch(Timestamp.class::isInstance)));
    }

    private record Call(String sql, Object[] args) {}

    private static final class RecordingJdbcTemplate extends JdbcTemplate {
        private final List<Call> calls = new ArrayList<>();

        @Override
        public int update(String sql, Object... args) {
            calls.add(new Call(sql, args));
            return 1;
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            calls.add(new Call(sql, args));
            return List.of();
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper) {
            calls.add(new Call(sql, new Object[0]));
            return List.of();
        }
    }
}
