package ru.hgd.sdlc.application.benchmark.port.result;

import java.util.List;
import java.util.UUID;

/** diff — BenchTaskDiff name (EASY | MEDIUM | HARD). */
public record BenchTaskView(UUID id, String taskKey, String title, List<String> tags, String diff) {}
