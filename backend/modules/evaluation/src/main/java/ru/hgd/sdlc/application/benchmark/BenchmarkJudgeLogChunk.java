package ru.hgd.sdlc.application.benchmark;

public record BenchmarkJudgeLogChunk(String content, long offset, long size, boolean running) {}
