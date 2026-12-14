package ru.hgd.sdlc.application.publication.port.out;

public record ScmProviderOption(
        String value,
        String label,
        boolean defaultProvider,
        String defaultApiBaseUrl
) {
}
