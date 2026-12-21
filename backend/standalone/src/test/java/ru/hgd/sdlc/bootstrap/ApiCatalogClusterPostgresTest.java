package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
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
import ru.hgd.sdlc.application.settings.CatalogOperations;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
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
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@DirtiesContext
@AutoConfigureMockMvc
@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "hgsdlc.application.role=api",
                "hgsdlc.worker.execution-profile-key=catalog-owner"})
class ApiCatalogClusterPostgresTest extends RuntimeIntegrationTestBase {
    private static final String REPAIR = "/api/settings/catalog/repair";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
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
    void catalogSaveReceiptsReplayAcrossApiReplicasAndCheckCurrentActor() throws Exception {
        String username = "catalog-receipt-operator";
        var operator = catalogOperator(username);
        String token = loginOverHttp(username, "catalog-test-password");
        var team = createTeam("catalog receipt team");
        try (var replica = startApiReplica(null)) {
            int replicaPort = port(replica);
            for (var save : catalogSaves("receipt", "organization")) {
                String key = UUID.randomUUID().toString();
                JsonNode accepted;
                try (var barrier = jdbcTemplate.getDataSource().getConnection()) {
                    barrier.setAutoCommit(false);
                    try (var statement = barrier.createStatement()) {
                        statement.executeQuery("""
                                SELECT catalog_key FROM catalog_operation_lease WHERE catalog_key='catalog' FOR UPDATE
                                """).close();
                    }
                    var first = http.sendAsync(httpRequest(apiPort, "POST", save.path(), token, save.body(), key),
                            HttpResponse.BodyHandlers.ofString());
                    var concurrent = http.sendAsync(httpRequest(replicaPort, "POST", save.path(), token, save.body(), key),
                            HttpResponse.BodyHandlers.ofString());
                    await().atMost(Duration.ofSeconds(8)).untilAsserted(() ->
                            assertThat(jdbcTemplate.queryForObject("""
                                    SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'
                                    AND query LIKE 'SELECT catalog_key FROM catalog_operation_lease WHERE catalog_key=%'
                                    """, Integer.class)).isGreaterThanOrEqualTo(2));
                    barrier.commit();
                    accepted = data(first.get(15, TimeUnit.SECONDS), 200);
                    assertThat(data(concurrent.get(15, TimeUnit.SECONDS), 200)).isEqualTo(accepted);
                }
                assertCatalogState(save, accepted, 1, 0);
                assertThat(accepted.path("publication_status").asText()).isEqualTo("pending_approval");
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT actor_user_id FROM idempotency_keys WHERE idempotency_key=? AND scope=?
                        """, UUID.class, key, save.scope())).isEqualTo(operator.getId());
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT response_status FROM idempotency_keys
                        WHERE idempotency_key=? AND scope=? AND completed_at IS NOT NULL
                        """, Integer.class, key, save.scope())).isEqualTo(200);
                String receiptBody = jdbcTemplate.queryForObject("""
                        SELECT CAST(response_json AS TEXT) FROM idempotency_keys WHERE idempotency_key=? AND scope=?
                        """, String.class, key, save.scope());
                assertThat(objectMapper.readTree(receiptBody)).isEqualTo(accepted);
                var completedAt = jdbcTemplate.queryForObject("""
                        SELECT completed_at FROM idempotency_keys WHERE idempotency_key=? AND scope=?
                        """, OffsetDateTime.class, key, save.scope());

                var changed = new HashMap<String, Object>(save.body());
                changed.put("resource_version", 99);
                data(request(replicaPort, "POST", save.path(), token, changed, key), 409);

                // Replay after the publication request locks the draft must not re-run save.
                data(request(replicaPort, "POST", save.path(), token, save.body(), UUID.randomUUID().toString()), 400);
                var operations = fixtureContext.getBean(CatalogOperations.class);
                try (var lease = operations.tryAcquire(CatalogOperationLeaseStore.Kind.FULL_REPAIR).orElseThrow()) {
                    assertThat(data(request(replicaPort, "POST", save.path(), token, save.body(), key), 200))
                            .isEqualTo(accepted);
                    data(request(replicaPort, "POST", save.path(), token, save.body(), UUID.randomUUID().toString()), 409);
                }

                // Recreate the legacy completed shape while preserving the original request hash.
                jdbcTemplate.update("""
                        UPDATE idempotency_keys SET actor_user_id=NULL, response_status=NULL
                        WHERE idempotency_key=? AND scope=?
                        """, key, save.scope());
                assertThat(data(request(replicaPort, "POST", save.path(), token, save.body(), key), 200))
                        .isEqualTo(accepted);
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT actor_user_id FROM idempotency_keys WHERE idempotency_key=? AND scope=?
                        """, UUID.class, key, save.scope())).isNull();
                jdbcTemplate.update("""
                        UPDATE idempotency_keys SET completed_at=NULL, response_json=NULL
                        WHERE idempotency_key=? AND scope=?
                        """, key, save.scope());
                data(request(replicaPort, "POST", save.path(), token, save.body(), key), 409);
                assertThat(count("idempotency_keys", "idempotency_key", key)).isEqualTo(1);
                jdbcTemplate.update("""
                        UPDATE idempotency_keys SET completed_at=?, response_json=CAST(? AS jsonb)
                        WHERE idempotency_key=? AND scope=?
                        """, completedAt, receiptBody, key, save.scope());

                operator.setEnabled(false);
                userRepository.save(operator);
                data(request(replicaPort, "POST", save.path(), token, save.body(), key), 401);
                operator.setEnabled(true);
                userRepository.save(operator);

                operator.setGlobalRole(null);
                operator.setTeamRole(TeamRole.DEV);
                operator.setTeamId(team.getId());
                operator.setRole(Role.DEV);
                operator.setRoles(Set.of(Role.DEV));
                userRepository.save(operator);
                data(request(replicaPort, "POST", save.path(), token, save.body(), key), 403);
                operator.setGlobalRole(GlobalRole.FLOW_CONFIGURATOR);
                operator.setTeamRole(null);
                operator.setTeamId(null);
                operator.setRole(Role.FLOW_CONFIGURATOR);
                operator.setRoles(Set.of(Role.FLOW_CONFIGURATOR));
                userRepository.save(operator);

                // Restore today's receipt shape to exercise the UUID check with a replacement account.
                jdbcTemplate.update("""
                        UPDATE idempotency_keys SET actor_user_id=?, response_status=200
                        WHERE idempotency_key=? AND scope=?
                        """, operator.getId(), key, save.scope());
                userRepository.delete(operator);
                UUID previousActor = operator.getId();
                operator = catalogOperator(username);
                token = loginOverHttp(username, "catalog-test-password");
                assertThat(operator.getId()).isNotEqualTo(previousActor);
                data(request(replicaPort, "POST", save.path(), token, save.body(), key), 409);
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT actor_user_id FROM idempotency_keys WHERE idempotency_key=? AND scope=?
                        """, UUID.class, key, save.scope())).isEqualTo(previousActor);
                jdbcTemplate.update("""
                        UPDATE idempotency_keys SET actor_user_id=NULL, response_status=NULL
                        WHERE idempotency_key=? AND scope=?
                        """, key, save.scope());
                data(request(replicaPort, "POST", save.path(), token, save.body(), key), 409);
                assertCatalogState(save, accepted, 1, 0);
            }
        }
    }

    @Test
    void catalogReceiptCompletionFailureRollsBackVersionFilesAndPublication() throws Exception {
        String admin = loginOverHttp("admin", "admin");
        try (var replica = startApiReplica(null)) {
            for (String scope : List.of("organization", "team")) {
                for (var save : catalogSaves("rollback-" + scope, scope)) {
                    String key = UUID.randomUUID().toString();
                    // Fail only completion of this receipt, after Catalog has saved its business result.
                    jdbcTemplate.execute("""
                            ALTER TABLE idempotency_keys ADD CONSTRAINT test_receipt_completion
                            CHECK (idempotency_key <> '%s' OR completed_at IS NULL)
                            """.formatted(key));
                    try {
                        data(request(apiPort, "POST", save.path(), admin, save.body(), key), 500);
                        assertThat(count("idempotency_keys", "idempotency_key", key)).isZero();
                        assertThat(count(save.table(), save.idColumn(), save.id())).isZero();
                        assertThat(count("publication_requests", "entity_id", save.id())).isZero();
                        assertThat(count("publication_jobs", "entity_id", save.id())).isZero();
                    } finally {
                        jdbcTemplate.execute("ALTER TABLE idempotency_keys DROP CONSTRAINT test_receipt_completion");
                    }
                    JsonNode accepted = data(request(port(replica), "POST", save.path(), admin, save.body(), key), 200);
                    assertCatalogState(save, accepted, scope.equals("organization") ? 1 : 0,
                            scope.equals("team") ? 1 : 0);
                    assertThat(data(request(apiPort, "POST", save.path(), admin, save.body(), key), 200))
                            .isEqualTo(accepted);
                    assertThat(count("idempotency_keys", "idempotency_key", key)).isEqualTo(1);
                }
            }
        }
    }

    @Test
    void catalogSaveNewKeyUpdatesDraftAndReplayReturnsAcceptedSnapshot() throws Exception {
        String admin = loginOverHttp("admin", "admin");
        for (var save : catalogSaves("draft", "organization")) {
            var original = new HashMap<String, Object>(save.body());
            original.put("publish", false);
            String originalKey = UUID.randomUUID().toString();
            JsonNode initial = data(request(apiPort, "POST", save.path(), admin, original, originalKey), 200);

            var update = new HashMap<>(original);
            update.put("resource_version", initial.path("resource_version").asLong());
            update.put("tags", List.of("receipt-updated"));
            String updateKey = UUID.randomUUID().toString();
            JsonNode updated = data(request(apiPort, "POST", save.path(), admin, update, updateKey), 200);
            assertThat(updated.path("resource_version").asLong()).isGreaterThan(initial.path("resource_version").asLong());
            assertCatalogState(save, updated, 0, 0);
            assertThat(data(request(apiPort, "POST", save.path(), admin, original, originalKey), 200))
                    .isEqualTo(initial);
            assertThat(data(request(apiPort, "POST", save.path(), admin, update, updateKey), 200))
                    .isEqualTo(updated);
            data(request(apiPort, "POST", save.path(), admin, original, UUID.randomUUID().toString()), 409);
            assertCatalogState(save, updated, 0, 0);
        }
    }

    @Test
    void catalogSaveRechecksRoleAfterWaitingForMutationLock() throws Exception {
        var operator = catalogOperator("catalog-waiting-operator");
        String token = loginOverHttp(operator.getUsername(), "catalog-test-password");
        var save = catalogSaves("waiting", "organization").getFirst();
        String key = UUID.randomUUID().toString();
        try (var barrier = jdbcTemplate.getDataSource().getConnection()) {
            barrier.setAutoCommit(false);
            try (var statement = barrier.createStatement()) {
                statement.executeQuery("""
                        SELECT catalog_key FROM catalog_operation_lease WHERE catalog_key='catalog' FOR UPDATE
                        """).close();
            }
            var pending = http.sendAsync(httpRequest(apiPort, "POST", save.path(), token, save.body(), key),
                    HttpResponse.BodyHandlers.ofString());
            await().atMost(Duration.ofSeconds(8)).untilAsserted(() ->
                    assertThat(jdbcTemplate.queryForObject("""
                            SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'
                            AND query LIKE 'SELECT catalog_key FROM catalog_operation_lease WHERE catalog_key=%'
                            """, Integer.class)).isPositive());

            var team = createTeam("catalog waiting team");
            operator.setGlobalRole(null);
            operator.setTeamRole(TeamRole.DEV);
            operator.setTeamId(team.getId());
            operator.setRole(Role.DEV);
            operator.setRoles(Set.of(Role.DEV));
            userRepository.save(operator);
            barrier.commit();
            data(pending.get(15, TimeUnit.SECONDS), 403);
        }
        assertThat(count("idempotency_keys", "idempotency_key", key)).isZero();
        assertThat(count(save.table(), save.idColumn(), save.id())).isZero();
        assertThat(count("publication_requests", "entity_id", save.id())).isZero();
    }

    private User catalogOperator(String username) {
        return userRepository.save(User.builder().id(UUID.randomUUID()).username(username).displayName(username)
                .globalRole(GlobalRole.FLOW_CONFIGURATOR).role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR)).passwordHash(passwordEncoder.encode("catalog-test-password"))
                .enabled(true).createdAt(Instant.now()).build());
    }

    private List<CatalogSave> catalogSaves(String prefix, String scope) {
        String flowId = prefix + "-flow";
        String skillId = prefix + "-skill";
        String subagentId = prefix + "-subagent";
        return List.of(
                new CatalogSave("flows", "flow_id", flowId, Map.of(
                        "flow_id", flowId, "flow_yaml", """
                                id: %s
                                version: "1.0"
                                canonical_name: %s@1.0
                                title: Receipt flow
                                start_node_id: done
                                failure_node_id: done
                                nodes:
                                  - id: done
                                    title: Done
                                    type: terminal
                                    execution_context: []
                                    produced_artifacts: []
                                    expected_mutations: []
                                """.formatted(flowId, flowId),
                        "resource_version", 0, "coding_agent", "claude", "team_code", "qa",
                        "platform_code", "BACK", "scope", scope, "publish", true)),
                new CatalogSave("skills", "skill_id", skillId, Map.of(
                        "skill_id", skillId, "name", "Receipt skill", "description", "A skill",
                        "resource_version", 0, "coding_agent", "claude", "team_code", "qa",
                        "platform_code", "BACK", "scope", scope, "publish", true,
                        "files", List.of(Map.of("path", "SKILL.md", "text_content", """
                                ---
                                name: Receipt skill
                                description: A skill
                                ---
                                # Receipt skill
                                """),
                                Map.of("path", "scripts/run.sh", "text_content", "echo receipt\n")))),
                new CatalogSave("subagents", "subagent_id", subagentId, Map.of(
                        "subagent_id", subagentId, "name", "Receipt subagent", "description", "A subagent",
                        "definition_content", "Review the example.\n",
                        "resource_version", 0, "coding_agent", "claude", "team_code", "qa",
                        "platform_code", "BACK", "scope", scope, "publish", true)));
    }

    private void assertCatalogState(CatalogSave save, JsonNode response, int requests, int jobs) {
        assertThat(count(save.table(), save.idColumn(), save.id())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT resource_version FROM " + save.table() + " WHERE " + save.idColumn() + "=?",
                Long.class, save.id())).isEqualTo(response.path("resource_version").asLong());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT canonical_name FROM " + save.table() + " WHERE " + save.idColumn() + "=?",
                String.class, save.id())).isEqualTo(response.path("canonical_name").asText());
        assertThat(count("publication_requests", "entity_id", save.id())).isEqualTo(requests);
        assertThat(count("publication_jobs", "entity_id", save.id())).isEqualTo(jobs);
        if (save.table().equals("skills")) {
            assertThat(jdbcTemplate.queryForList("""
                    SELECT f.path FROM skill_files f JOIN skills s ON f.skill_version_id=s.id
                    WHERE s.skill_id=? ORDER BY f.path
                    """, String.class, save.id())).containsExactly("SKILL.md", "scripts/run.sh");
        }
    }

    private int count(String table, String column, String value) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + table + " WHERE " + column + "=?",
                Integer.class, value);
    }

    private record CatalogSave(String table, String idColumn, String id, Map<String, ?> body) {
        String scope() {
            return table + ".save";
        }

        String path() {
            return "/api/" + table + "/" + id + "/save";
        }
    }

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
        when(scm.createOrFindPullRequest(org.mockito.ArgumentMatchers.any(),anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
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
                // журнал действий: первым идёт CallScope, ветка — восьмой аргумент
                branchWithPr.set(invocation.getArgument(7));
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
        return StandaloneTestEnvironment.application(ApiApplication.class)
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
                        "--hgsdlc.application.role=api");
    }

    private int port(ConfigurableApplicationContext context) {
        return ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    private HttpResponse<String> request(int port, String method, String path, String token, Map<String, ?> body) throws Exception {
        return request(port, method, path, token, body, null);
    }

    private HttpResponse<String> request(int port, String method, String path, String token,
            Map<String, ?> body, String idempotencyKey) throws Exception {
        return http.send(httpRequest(port, method, path, token, body, idempotencyKey),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest httpRequest(int port, String method, String path, String token,
            Map<String, ?> body, String idempotencyKey) throws IOException {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20));
        if (token != null) {
            assertThat(token).isNotBlank();
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        return builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build();
    }

    private JsonNode data(HttpResponse<String> response, int status) throws IOException {
        var envelope = objectMapper.readTree(response.body());
        assertThat(response.statusCode()).as("%s %s\n%s", response.request().method(), response.uri(),
                envelope.path("error").path("message").asText()).isEqualTo(status);
        return envelope.path("data");
    }

}
