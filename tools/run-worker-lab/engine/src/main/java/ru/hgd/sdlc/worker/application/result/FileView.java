package ru.hgd.sdlc.worker.application.result;

public record FileView(String path, String sha256, byte[] bytes) {}
