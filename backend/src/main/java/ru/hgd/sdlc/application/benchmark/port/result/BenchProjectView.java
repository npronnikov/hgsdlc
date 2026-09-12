package ru.hgd.sdlc.application.benchmark.port.result;

import java.util.UUID;

/** Проект с проиндексированными задачами бенчмарка (GET /api/benchmark/projects). */
public record BenchProjectView(UUID id, String name, int tasksCount) {}
