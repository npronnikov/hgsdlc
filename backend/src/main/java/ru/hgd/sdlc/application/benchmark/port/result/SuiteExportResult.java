package ru.hgd.sdlc.application.benchmark.port.result;

public record SuiteExportResult(String filename, String contentType, byte[] content) {}
