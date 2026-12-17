package ru.hgd.sdlc.application.publication;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceControlTenantConfigurationTest {

    @ParameterizedTest
    @ValueSource(strings = {"https://scm.example.com", "https://api.scm.example.com",
            "https://API.SCM.EXAMPLE.COM:8443/sc/api/v3", "http://scm.example.com:1",
            "https://scm.example.com:65535"})
    void resolvesTenantFromYamlHostMap(String url) throws Exception {
        SourceControlScmApiClient client = client("""
                tenants-by-host:
                  scm.example.com: team-tenant
                """);
        assertEquals("team-tenant", client.resolveTenantId(url));
    }

    @Test
    void normalizesConfiguredHostKeys() throws Exception {
        SourceControlScmApiClient client = client("""
                tenants-by-host:
                  API.SCM.EXAMPLE.COM: team-tenant
                """);
        assertEquals("team-tenant", client.resolveTenantId("https://scm.example.com"));
    }

    @Test
    void unknownHostWithoutDefaultReportsMissingTenant() throws Exception {
        SourceControlScmApiClient client = client("tenants-by-host: {}\n");
        ValidationException error = assertThrows(ValidationException.class,
                () -> client.resolveTenantId("https://unknown.example.com"));
        assertTrue(error.getMessage().contains("unknown.example.com"));
        assertTrue(error.getMessage().contains("tenants-by-host"));
    }

    @Test
    void explicitDefaultAppliesOnlyToUnknownHost() throws Exception {
        SourceControlScmApiClient client = client("""
                default-tenant-id: fallback-tenant
                tenants-by-host:
                  scm.example.com: team-tenant
                """);
        assertEquals("team-tenant", client.resolveTenantId("https://api.scm.example.com"));
        assertEquals("fallback-tenant", client.resolveTenantId("https://unknown.example.com"));
    }

    @Test
    void blankDefaultDoesNotEnableFallback() throws Exception {
        SourceControlScmApiClient client = client("default-tenant-id: '  '\n");
        assertThrows(ValidationException.class, () -> client.resolveTenantId("https://unknown.example.com"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "not a URL", "scm.example.com", "/sc/api/v3", "https://",
            "https://bad host", "ftp://scm.example.com", "https://scm.example.com:0",
            "https://scm.example.com:65536", "https://scm.example.com:70000", "https://scm.example.com:",
            "https://scm.example.com?route=x", "https://scm.example.com?", "https://scm.example.com/#fragment",
            "https://scm.example.com#", "https://scm.example.com/sc/api/v3?route=x"})
    void invalidUrlNeverUsesFallback(String url) throws Exception {
        SourceControlScmApiClient client = client("default-tenant-id: fallback-tenant\n");
        ValidationException error = assertThrows(ValidationException.class, () -> client.resolveTenantId(url));
        assertTrue(error.getMessage().contains("scm_api_base_url"));
    }

    @Test
    void blankMappedTenantIsRejectedInsteadOfUsingFallback() throws Exception {
        assertThrows(ValidationException.class, () -> client("""
                default-tenant-id: fallback-tenant
                tenants-by-host:
                  scm.example.com: '  '
                """));
    }

    @ParameterizedTest
    @ValueSource(strings = {"tenant#fragment", "tenant?query=x", "tenant/other", "tenant\\other",
            "tenant%2Fother", "tenant with spaces", ".", ".."})
    void unsafeMappedTenantIsRejectedAtStartup(String tenant) {
        ValidationException error = assertThrows(ValidationException.class, () -> client(
                "tenants-by-host:\n  scm.example.com: '" + tenant + "'\n"));
        assertTrue(error.getMessage().contains("tenants-by-host"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"tenant#fragment", "tenant?query=x", "tenant/other", "tenant\\other",
            "tenant%2Fother", "tenant with spaces", ".", ".."})
    void unsafeDefaultTenantIsRejectedAtStartup(String tenant) {
        ValidationException error = assertThrows(ValidationException.class, () -> client(
                "default-tenant-id: '" + tenant + "'\n"));
        assertTrue(error.getMessage().contains("default-tenant-id"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"team-tenant", "team_01.prod~a", "12345678-1234-4234-8234-123456789abc"})
    void safeTenantSegmentsAreAcceptedForBothMapAndFallback(String tenant) throws Exception {
        SourceControlScmApiClient client = client("default-tenant-id: '" + tenant
                + "'\ntenants-by-host:\n  scm.example.com: '" + tenant + "'\n");
        assertEquals(tenant, client.resolveTenantId("https://scm.example.com"));
        assertEquals(tenant, client.resolveTenantId("https://unknown.example.com"));
    }

    @Test
    void conflictingHostAliasesAreRejected() throws Exception {
        assertThrows(ValidationException.class, () -> client("""
                tenants-by-host:
                  scm.example.com: first-tenant
                  api.scm.example.com: second-tenant
                """));
    }

    @Test
    void yamlResolvesMultipleHostMappingsWithoutImplicitFallback() throws Exception {
        SourceControlScmApiClient client = client("""
                tenants-by-host:
                  host-a.example.com: tenant-a
                  host-b.example.com: tenant-b
                  host-c.example.com: tenant-c
                  host-d.example.com: tenant-d
                  host-e.example.com: tenant-e
                """);
        assertEquals("tenant-a", client.resolveTenantId("https://api.host-a.example.com"));
        assertEquals("tenant-b", client.resolveTenantId("https://host-b.example.com"));
        assertEquals("tenant-c", client.resolveTenantId("https://host-c.example.com"));
        assertEquals("tenant-d", client.resolveTenantId("https://host-d.example.com"));
        assertEquals("tenant-e", client.resolveTenantId("https://host-e.example.com"));
        assertThrows(ValidationException.class, () -> client.resolveTenantId("https://unknown.example.com"));
    }

    @Test
    void createAndFetchUseConfiguredTenantInRequestPath() throws Exception {
        SourceControlScmApiClient client = client("""
                tenants-by-host:
                  127.0.0.1: custom-tenant
                """);
        List<String> paths = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"index\":1,\"state\":\"merged\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders("POST".equals(exchange.getRequestMethod()) ? 201 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            assertEquals(1, client.createOrFindPullRequest("https://scm.example.com/owner/repo.git", "main",
                    "source-control", baseUrl, "token", "bot", "feature", "Title", "Description").number());
            assertTrue(client.fetchPrState(new PrCoordinates("owner", "repo", 1), "token",
                    "source-control", baseUrl + "/sc/api/v3/", "bot").merged());
            assertEquals(List.of("/sc/api/v3/repos/custom-tenant/owner/repo/pulls",
                    "/sc/api/v3/repos/custom-tenant/owner/repo/pulls/1"), paths);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void recoveryListsAllPullRequestStatesOnConfiguredTenant() throws Exception {
        SourceControlScmApiClient client = client("""
                tenants-by-host:
                  127.0.0.1: custom-tenant
                """);
        List<String> queries = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sc/api/v3/repos/custom-tenant/owner/repo/pulls", exchange -> {
            queries.add(exchange.getRequestURI().getQuery());
            byte[] body = """
                    [{"index":42,"state":"merged","html_url":"https://scm.example.com/sc/owner/repo/pulls/42",
                      "head":{"ref":"feature","repo":{"full_name":"owner/repo"}},"base":{"ref":"main"}}]
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var result = client.findExistingPullRequest("https://scm.example.com/owner/repo.git", "main",
                    "source-control", base, "token", "bot", "feature");
            assertEquals(42, result.orElseThrow().number());
            assertEquals(List.of("state=all&head=feature&base=main&per_page=100&page=1"), queries);
        } finally {
            server.stop(0);
        }
    }

    private static SourceControlScmApiClient client(String tenantYaml) throws Exception {
        String yaml = """
                scm:
                  providers:
                    source-control:
                      ui-pr-path: '.*'
                      api-pr-path: '.*'
                """ + tenantYaml.indent(6);
        return new SourceControlScmApiClient(properties(new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8))));
    }

    private static ScmProviderProperties properties(Resource yaml) throws Exception {
        var sources = new YamlPropertySourceLoader().load("scm-test", yaml);
        return new Binder(ConfigurationPropertySources.from(sources), new PropertySourcesPlaceholdersResolver(sources))
                .bind("scm", Bindable.of(ScmProviderProperties.class)).get();
    }
}
