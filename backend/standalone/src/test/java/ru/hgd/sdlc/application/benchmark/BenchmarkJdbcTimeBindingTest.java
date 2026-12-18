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
import static org.mockito.Mockito.mock;

class BenchmarkJdbcTimeBindingTest {
    @Test
    void basketCreationUsesJdbcTimestamps() {
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        ObjectMapper json = new ObjectMapper();

        new BenchmarkBasketService(jdbc, null, json, mock(BenchmarkCaseOwnership.class))
                .create(UUID.randomUUID(), "reference@1", List.of("api"), "operator");
        assertFalse(jdbc.calls.stream().flatMap(call -> List.of(call.args()).stream())
                .anyMatch(Instant.class::isInstance));
        assertTrue(jdbc.calls.stream().anyMatch(call -> call.sql().contains("INSERT INTO benchmark_baskets")
                && List.of(call.args()).stream().filter(Timestamp.class::isInstance).count() == 2));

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
