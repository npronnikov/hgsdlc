package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentApprovalStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(classes = HgdSdlcApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "hgsdlc.application.role=api", "hgsdlc.test.worker-fixture=foundation",
                "hgsdlc.worker.execution-profile-key=catalog-owner"})
class ApiCatalogClusterPostgresTest extends RuntimeIntegrationTestBase {
    private static final String SCHEMA = "classpath:db/changelog/test-worker-execution-v2-schema.yaml";
    private static final String REPAIR = "/api/settings/catalog/repair";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.change-log", () -> SCHEMA);
    }

    @LocalServerPort
    int apiPort;

    @Autowired
    SubagentRepository subagents;
    @Autowired
    PublicationService publications;

    @AfterEach
    void clearFixtures() {
        jdbcTemplate.update("DELETE FROM publication_jobs");
        jdbcTemplate.update("DELETE FROM publication_requests");
        jdbcTemplate.update("DELETE FROM run_workers");
    }

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void eitherApiImportsWithoutAnyWorker() throws Exception {
        Path apiWorkspace = tempDir.resolve("api-workspace");
        configureRuntime(apiWorkspace, initGitRemoteRepoOnce().toUri().toString());
        String admin = loginOverHttp("admin", "admin");
        var team = createTeam("catalog reader team");
        var reader = createTeamUser("catalog-reader", "catalog-test-password", TeamRole.DEV, team.getId());
        String readerToken = loginOverHttp(reader.getUsername(), "catalog-test-password");
        assertThat(data(repair(apiPort, admin), 200).path("status").asText()).isEqualTo("completed");
        try (var replica = startApiReplica(null)) {
            var response = data(repair(port(replica), admin), 200);
            assertThat(response.path("status").asText()).isEqualTo("completed");
            assertThat(response.path("requested_by").asText()).isEqualTo("admin");
            assertThat(repair(port(replica), readerToken).statusCode()).isEqualTo(403);
        }
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM run_workers", Integer.class)).isZero();
        assertThat(apiWorkspace.resolve(".catalog-repo")).doesNotExist();
    }

    @Test
    void organizationPublicationCanBePolledByAnotherApiAfterPublisherStops() throws Exception {
        Path remote = initGitRemoteRepo();
        Path apiWorkspace = tempDir.resolve("api-publication");
        configureRuntime(apiWorkspace, remote.toUri().toString());
        String admin = loginOverHttp("admin", "admin");
        var subagent = pendingSubagent("publication-api-test", "organization");
        var teamSubagent = pendingSubagent("publication-team-test", "team");
        assertThat(data(request(apiPort, "POST", publicationPath(teamSubagent, "approve"), admin, null), 200)
                .path("publication_status").asText()).isEqualTo("published");
        var coordinates = coordinates(remote);
        String url = prUrl(coordinates);
        var scm = mock(ScmPrService.class);
        when(scm.createOrFindPullRequest(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), anyString())).thenReturn(new PrResult(url, 42));
        when(scm.parsePrUrl(url)).thenReturn(coordinates);
        try (var replica = startApiReplica(scm)) {
            var response = data(request(port(replica), "POST", publicationPath(subagent, "approve"), admin, null), 200);
            assertThat(response.path("publication_status").asText()).isEqualTo("publishing");
            assertThat(response.path("published_pr_url").asText()).isEqualTo(url);
            assertThat(storedStatus(subagent)).isEqualTo(PublicationStatus.PUBLISHING);
        }
        String branch = jdbcTemplate.queryForObject("SELECT branch_name FROM publication_jobs WHERE entity_id=?",
                String.class, subagent.getSubagentId());
        String sha = runFixtureCommand(remote, "git", "rev-parse", "refs/heads/" + branch).trim();
        when(scm.fetchPrState(eq(coordinates), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new PrState(true, true, "merged-sha", branch, "main", sha));
        try (var poller = startApiReplica(scm)) {
            poller.getBean(PublicationPrPollService.class).pollPrMergeStatus();
            assertThat(storedStatus(subagent)).isEqualTo(PublicationStatus.PUBLISHED);
        }
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM run_workers", Integer.class)).isZero();
        assertThat(apiWorkspace.resolve(".catalog-repo")).doesNotExist();
    }

    @Test
    void lostPrResponseIsReconciledAcrossApiReplicasEvenAfterBranchRemoval() throws Exception {
        Path remote = initGitRemoteRepo();
        configureRuntime(tempDir.resolve("api-recovery"), remote.toUri().toString());
        String admin = loginOverHttp("admin", "admin");
        var subagent = pendingSubagent("publication-reconciliation-test", "organization");
        var coordinates = coordinates(remote);
        var existing = new PrResult(prUrl(coordinates), 42);
        var branchWithPr = new AtomicReference<String>();
        var prCreations = new AtomicInteger();
        var sourceSha = new AtomicReference<String>();
        var scm = mock(ScmPrService.class, invocation -> switch (invocation.getMethod().getName()) {
            case "createOrFindPullRequest" -> {
                prCreations.incrementAndGet();
                branchWithPr.set(invocation.getArgument(6));
                throw new ValidationException("Simulated lost SCM response");
            }
            case "findExistingPullRequest" -> Optional.of(existing);
            case "parsePrUrl" -> coordinates;
            case "fetchPrState" -> new PrState(true, true, "merged-sha", branchWithPr.get(), "main", sourceSha.get());
            default -> throw new AssertionError("Unexpected SCM call: " + invocation.getMethod().getName());
        });
        try (var first = startApiReplica(scm)) {
            assertThat(request(port(first), "POST", publicationPath(subagent, "approve"), admin, null).statusCode()).isEqualTo(400);
            assertThat(storedStatus(subagent)).isEqualTo(PublicationStatus.FAILED);
        }
        String ref = "refs/heads/" + branchWithPr.get();
        sourceSha.set(runFixtureCommand(remote, "git", "rev-parse", ref).trim());
        runFixtureCommand(remote, "git", "update-ref", "-d", ref);
        try (var second = startApiReplica(scm)) {
            second.getBean(PublicationPrPollService.class).pollPrMergeStatus();
            assertThat(storedStatus(subagent)).isEqualTo(PublicationStatus.PUBLISHED);
        }
        assertThat(prCreations.get()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM publication_jobs WHERE entity_id=?",
                Integer.class, subagent.getSubagentId())).isEqualTo(1);
    }

    @Test
    void publicationRejectsCanonicalVersionAlreadyInGit() throws Exception {
        Path remote = initGitRemoteRepo();
        configureRuntime(tempDir.resolve("api-existing-version"), remote.toUri().toString());
        String admin = loginOverHttp("admin", "admin");
        var subagent = pendingSubagent("publication-existing-version", "organization");
        Path checkout = tempDir.resolve("existing-version-checkout");
        runFixtureCommand(tempDir, "git", "clone", remote.toString(), checkout.toString());
        Path version = Files.createDirectories(checkout.resolve("subagents/publication-existing-version/1.0"));
        Files.writeString(version.resolve("publication-existing-version.md"), "Previously published content\n");
        runFixtureCommand(checkout, "git", "add", ".");
        runFixtureCommand(checkout, "git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.test", "commit", "-m", "existing version");
        runFixtureCommand(checkout, "git", "push", "origin", "main");
        var scm = mock(ScmPrService.class);
        try (var replica = startApiReplica(scm)) {
            var response = request(port(replica), "POST", publicationPath(subagent, "approve"), admin, null);
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body()).contains("Catalog version already exists in Git");
            assertThat(storedStatus(subagent)).isEqualTo(PublicationStatus.FAILED);
        }
        assertThat(runFixtureCommand(remote, "git", "for-each-ref", "--format=%(refname)", "refs/heads/").trim())
                .isEqualTo("refs/heads/main");
    }

    private PrCoordinates coordinates(Path remote) {
        return new PrCoordinates(remote.getParent().getFileName().toString(), "remote-repo", 42);
    }

    private String prUrl(PrCoordinates coordinates) {
        return "https://api.github.com/repos/" + coordinates.owner() + "/" + coordinates.repo() + "/pulls/42";
    }

    private SubagentVersion pendingSubagent(String id, String scope) {
        var subagent = subagents.save(SubagentVersion.builder().id(UUID.randomUUID()).subagentId(id).version("1.0")
                .canonicalName(id + "@1.0").name(id).description("Publication fixture").codingAgent(SubagentProvider.CLAUDE)
                .definitionContent("Review the example.\n").scope(scope).status(SubagentStatus.DRAFT)
                .approvalStatus(SubagentApprovalStatus.PENDING_APPROVAL).publicationStatus(PublicationStatus.PENDING_APPROVAL)
                .savedBy("catalog-author").savedAt(Instant.now()).build());
        publications.upsertSubagentRequest(subagent, "catalog-author");
        return subagent;
    }

    private PublicationStatus storedStatus(SubagentVersion subagent) {
        return subagents.findById(subagent.getId()).orElseThrow().getPublicationStatus();
    }

    private String publicationPath(SubagentVersion subagent, String action) {
        return "/api/publications/subagents/" + subagent.getSubagentId() + "/versions/" + subagent.getVersion() + "/" + action;
    }

    private HttpResponse<String> repair(int port, String token) throws Exception {
        return request(port, "PUT", REPAIR, token, Map.of("mode", "pull_remote"));
    }

    private String loginOverHttp(String username, String password) throws Exception {
        return data(request(apiPort, "POST", "/api/auth/login", null,
                Map.of("username", username, "password", password)), 200).path("token").asText();
    }

    private ConfigurableApplicationContext startApiReplica(ScmPrService scm) {
        return new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                .initializers(application -> application.addBeanFactoryPostProcessor(beans -> {
                    if (scm != null) {
                        var definition = BeanDefinitionBuilder.genericBeanDefinition(ScmPrService.class, () -> scm)
                                .getBeanDefinition();
                        definition.setPrimary(true);
                        ((BeanDefinitionRegistry) beans).registerBeanDefinition("catalogTestScm", definition);
                    }
                }))
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                        "--hgsdlc.application.role=api", "--hgsdlc.test.worker-fixture=foundation",
                        "--runtime.pr-queue.initial-delay-ms=3600000");
    }

    private int port(ConfigurableApplicationContext context) {
        return ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    private HttpResponse<String> request(int port, String method, String path, String token, Map<String, ?> body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) {
            assertThat(token).isNotBlank();
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response, int status) throws IOException {
        var envelope = objectMapper.readTree(response.body());
        assertThat(response.statusCode()).as("%s %s\n%s", response.request().method(), response.uri(),
                envelope.path("error").path("message").asText()).isEqualTo(status);
        return envelope.path("data");
    }

}
