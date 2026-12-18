package ru.hgd.sdlc.application.benchmark;

public record BenchmarkJudgeResult(String raw, String reference, String candidate, String error) {
    public boolean valid() {
        return error == null;
    }
}
