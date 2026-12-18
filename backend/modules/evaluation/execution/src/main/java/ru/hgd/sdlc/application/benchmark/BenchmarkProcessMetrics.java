package ru.hgd.sdlc.application.benchmark;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class BenchmarkProcessMetrics {
    private BenchmarkProcessMetrics() {}

    static Map<String, Object> collect(JdbcTemplate jdbc, UUID source, UUID candidate) {
        return Map.of("reference", metricsFor(jdbc, source), "challenger", metricsFor(jdbc, candidate));
    }

    private static Map<String, Object> metricsFor(JdbcTemplate jdbc, UUID runId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("node_executions", jdbc.queryForObject("SELECT COUNT(*) FROM node_executions WHERE run_id=?", Integer.class, runId));
        result.put("gate_instances", jdbc.queryForObject("SELECT COUNT(*) FROM gate_instances WHERE run_id=?", Integer.class, runId));
        result.put("rework_events", jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE run_id=? AND event_type LIKE '%rework%'", Integer.class, runId));
        result.put("takeover_events", jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE run_id=? AND event_type LIKE '%takeover%'", Integer.class, runId));
        return result;
    }
}
