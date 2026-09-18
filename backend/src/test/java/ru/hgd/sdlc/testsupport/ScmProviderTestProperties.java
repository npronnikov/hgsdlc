package ru.hgd.sdlc.testsupport;

import ru.hgd.sdlc.application.publication.ScmProviderProperties;

import java.util.LinkedHashMap;
import java.util.Map;

public final class ScmProviderTestProperties {

    private ScmProviderTestProperties() {
    }

    public static ScmProviderProperties create() {
        ScmProviderProperties properties = new ScmProviderProperties();
        Map<String, ScmProviderProperties.Provider> providers = new LinkedHashMap<>();
        providers.put("github", provider(
                true,
                "https://api.github.com",
                "^/([^/]+)/([^/]+)/(?:pull|pulls)/(\\d+)$",
                "^/(?:api/v1/)?repos/([^/]+)/([^/]+)/pulls/(\\d+)$"
        ));
        providers.put("gitlab", provider(
                false,
                "https://gitlab.com",
                "^/(?<project>[^/]+(?:/[^/]+)+)/-/merge_requests/(?<number>\\d+)$",
                "^/api/v4/projects/(?<project>.+)/merge_requests/(?<number>\\d+)$"
        ));
        providers.put("gitea", provider(
                false,
                "https://api.gitverse.ru",
                "^/([^/]+)/([^/]+)/(?:pull|pulls)/(\\d+)$",
                "^/(?:api/v1/)?repos/([^/]+)/([^/]+)/pulls/(\\d+)$"
        ));
        providers.put("bitbucket", provider(
                false,
                "",
                "^/(?:projects|users)/([^/]+)/repos/([^/]+)/pull-requests/(\\d+)$",
                "^/(?:rest/api/1\\.0/)?(?:projects|users)/([^/]+)/repos/([^/]+)/pull-requests/(\\d+)$"
        ));
        providers.put("bitbucket-cloud", provider(
                false,
                "https://api.bitbucket.org/2.0",
                "^/([^/]+)/([^/]+)/pull-requests/(\\d+)$",
                "^/repositories/([^/]+)/([^/]+)/pullrequests/(\\d+)$"
        ));
        providers.put("source-control", provider(
                false,
                "https://scm.example.com",
                "^/sc/(?<owner>[^/]+)/(?<repo>[^/]+)/pulls/(?<number>\\d+)$",
                "^/sc/api/v3/repos/[^/]+/(?<owner>[^/]+)/(?<repo>[^/]+)/pulls/(?<number>\\d+)$"
        ));
        properties.setProviders(providers);
        properties.requireProvider("source-control").setTenantsByHost(Map.of(
                "127.0.0.1", "test-tenant",
                "scm.example.com", "test-tenant"
        ));
        return properties;
    }

    private static ScmProviderProperties.Provider provider(
            boolean defaultProvider,
            String defaultApiBaseUrl,
            String uiPrPath,
            String apiPrPath
    ) {
        ScmProviderProperties.Provider provider = new ScmProviderProperties.Provider();
        provider.setEnabled(true);
        provider.setDefaultProvider(defaultProvider);
        provider.setDefaultApiBaseUrl(defaultApiBaseUrl);
        provider.setUiPrPath(uiPrPath);
        provider.setApiPrPath(apiPrPath);
        return provider;
    }
}
