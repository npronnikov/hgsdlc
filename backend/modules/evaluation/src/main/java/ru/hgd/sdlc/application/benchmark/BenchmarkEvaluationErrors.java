package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

final class BenchmarkEvaluationErrors {
    private BenchmarkEvaluationErrors() {}

    static String toErrorJson(String message) {
        try { return new ObjectMapper().writeValueAsString(List.of(message)); }
        catch (Exception ex) { return "[]"; }
    }
}
