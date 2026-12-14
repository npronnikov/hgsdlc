package ru.hgd.sdlc.application.benchmark;

import java.time.Instant;
import java.util.Map;

public record BenchmarkSourceHealth(Instant checkedAt, String status, String reason, Map<String, Object> manifest) {}
