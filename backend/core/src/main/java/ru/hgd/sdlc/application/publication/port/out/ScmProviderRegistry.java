package ru.hgd.sdlc.application.publication.port.out;

import java.util.List;

public interface ScmProviderRegistry {

    List<ScmProviderOption> availableProviders();

    String defaultProvider();

    String normalizeScmProvider(String rawProvider);

    String normalizeScmApiBaseUrl(String provider, String rawBaseUrl);
}
