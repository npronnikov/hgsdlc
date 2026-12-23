package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class McpSettingsPersistenceTest {
    @Autowired
    private McpSettingsService service;

    @Autowired
    private McpServerSecretRepository secretRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SecretStorePort secretStore;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private McpRunSnapshotService snapshots;

    @Autowired
    private McpWorkspaceMaterializer materializer;

    @TempDir
    private Path workspace;

    @BeforeEach
    void setUp() {
        service.list().forEach(server -> service.delete(server.id(), server.resourceVersion()));
    }

    @Test
    void rotatingSecretCreatesNewVersionAndPreservesPreviousVersion() throws Exception {
        int initialCount = storedSecretCount();
        McpServerSettingRecord created = service.create(new CreateMcpServerSettingCommand(
                "github",
                "GitHub tools",
                true,
                configWithToken("first-secret")
        ), actor());
        UUID originalSecretId = secretId(created);

        McpServerSettingRecord updated = service.update(created.id(), new UpdateMcpServerSettingCommand(
                "github",
                "GitHub tools",
                true,
                configWithToken("second-secret"),
                created.resourceVersion()
        ), actor());
        UUID rotatedSecretId = secretId(updated);

        Assertions.assertNotEquals(originalSecretId, rotatedSecretId);
        Assertions.assertEquals(
                "first-secret",
                secretRepository.resolve(originalSecretId).orElseThrow()
        );
        Assertions.assertEquals(
                "second-secret",
                secretRepository.resolve(rotatedSecretId).orElseThrow()
        );
        Assertions.assertEquals(2, secretRepository.findByServerId(created.id()).size());
        Assertions.assertEquals(initialCount + 2, storedSecretCount());
        String ref = secretRepository.findById(rotatedSecretId).orElseThrow().getSecretRef();
        Assertions.assertTrue(ref.startsWith("encdb://"));
        String ciphertext = jdbcTemplate.queryForObject(
                "SELECT ciphertext FROM secret_store_entries WHERE id = ?", String.class,
                UUID.fromString(ref.substring("encdb://".length())));
        Assertions.assertTrue(ciphertext.startsWith("v1:"));
        Assertions.assertFalse(ciphertext.contains("second-secret"));
        service.delete(updated.id(), updated.resourceVersion());
        Assertions.assertTrue(secretRepository.resolve(originalSecretId).isEmpty());
        Assertions.assertTrue(secretRepository.resolve(rotatedSecretId).isEmpty());
        Assertions.assertEquals(initialCount, storedSecretCount());
    }

    @Test
    void resetSecretRequiresReentryButSnapshotKeepsItsOriginalId() throws Exception {
        int initialCount = storedSecretCount();
        var created = createWithToken("before-upgrade");
        UUID resetId = secretId(created);
        NodeModel node = NodeModel.builder().id("ai").type("ai").mcpRefs(List.of("github")).build();
        FlowModel flow = FlowModel.builder().codingAgent("codex").nodes(List.of(node)).build();
        McpRunSnapshot original = snapshots.createSnapshot(flow, "codex", Map.of());
        String ref = secretRepository.findById(resetId).orElseThrow().getSecretRef();
        // Model the post-upgrade state: original metadata and UUID are retained; the value is gone.
        secretStore.delete(ref);
        jdbcTemplate.update("UPDATE mcp_server_secrets SET secret_ref = NULL WHERE id = ?", resetId);

        JsonNode value = service.list().getFirst().config().path("environment").get(0).path("value");
        Assertions.assertEquals("SECRET", value.path("kind").asText());
        Assertions.assertFalse(value.has("secret_id"));
        Assertions.assertTrue(secretRepository.resolve(resetId).isEmpty());
        ValidationException error = Assertions.assertThrows(ValidationException.class,
                () -> service.update(created.id(), new UpdateMcpServerSettingCommand(
                        "github", "tools", true, created.config(), created.resourceVersion()), actor()));
        Assertions.assertTrue(error.getMessage().contains("env:GITHUB_TOKEN"));
        Assertions.assertEquals(resetId.toString(), snapshots.createSnapshot(flow, "codex", Map.of())
                .settings().get("github").config().path("environment").get(0).path("value").path("secret_id").asText());

        var updated = service.update(created.id(), new UpdateMcpServerSettingCommand(
                "github", "tools", true, configWithToken("after-upgrade"), created.resourceVersion()), actor());
        Assertions.assertNotEquals(resetId, secretId(updated));
        RunEntity oldRun = RunEntity.builder().mcpSnapshotJson(objectMapper.writeValueAsString(original)).build();
        ValidationException unavailable = Assertions.assertThrows(ValidationException.class,
                () -> materializer.materialize(oldRun, flow, node, workspace, workspace));
        Assertions.assertTrue(unavailable.getMessage().contains("MCP secret is unavailable"));
        RunEntity newRun = RunEntity.builder().mcpSnapshotJson(
                objectMapper.writeValueAsString(snapshots.createSnapshot(flow, "codex", Map.of()))).build();
        var server = Assertions.assertInstanceOf(AcpMcpServer.Stdio.class,
                materializer.materialize(newRun, flow, node, workspace, workspace).getFirst());
        Assertions.assertEquals(List.of(new AcpMcpServer.Entry("GITHUB_TOKEN", "after-upgrade")), server.env());
        service.delete(updated.id(), updated.resourceVersion());
        Assertions.assertTrue(secretRepository.findByServerId(created.id()).isEmpty());
        Assertions.assertEquals(initialCount, storedSecretCount());
    }

    @Test
    void missingOrCorruptStoredSecretResolvesAsUnavailable() throws Exception {
        var created = createWithToken("sensitive-value");
        UUID id = secretId(created);
        String ref = secretRepository.findById(id).orElseThrow().getSecretRef();
        jdbcTemplate.update("UPDATE secret_store_entries SET ciphertext = ? WHERE id = ?", "v1:invalid",
                UUID.fromString(ref.substring("encdb://".length())));
        Assertions.assertTrue(secretRepository.resolve(id).isEmpty());
        secretStore.delete(ref);
        Assertions.assertTrue(secretRepository.resolve(id).isEmpty());
        Assertions.assertEquals(id.toString(),
                service.list().getFirst().config().at("/environment/0/value/secret_id").asText());
    }

    @Test
    void invalidSecondBindingRollsBackSecretStoredForFirst() throws Exception {
        int initialCount = storedSecretCount();
        JsonNode config = objectMapper.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"npx"},
                 "environment":[
                    {"name":"FIRST","value":{"kind":"SECRET","value":"first"}},
                    {"name":"SECOND","value":{"kind":"SECRET","secret_id":"%s"}}
                 ]}
                """.formatted(UUID.randomUUID()));
        Assertions.assertThrows(ValidationException.class,
                () -> service.create(new CreateMcpServerSettingCommand("github", "tools", true, config), actor()));
        Assertions.assertTrue(service.list().isEmpty());
        Assertions.assertEquals(initialCount, storedSecretCount());
    }

    @Test
    void rollbackRestoresConfigurationAndSecretVersions() throws Exception {
        int initialCount = storedSecretCount();
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        JsonNode first = configWithToken("first");
        transaction.executeWithoutResult(status -> {
            service.create(new CreateMcpServerSettingCommand("github", "tools", true, first), actor());
            status.setRollbackOnly();
        });
        Assertions.assertTrue(service.list().isEmpty());
        Assertions.assertEquals(initialCount, storedSecretCount());

        var created = createWithToken("first");
        JsonNode second = configWithToken("second");
        transaction.executeWithoutResult(status -> {
            service.update(created.id(), new UpdateMcpServerSettingCommand(
                    "github", "tools", true, second, created.resourceVersion()), actor());
            status.setRollbackOnly();
        });
        Assertions.assertEquals(created.config(), service.list().getFirst().config());
        Assertions.assertEquals(initialCount + 1, storedSecretCount());
        transaction.executeWithoutResult(status -> {
            service.delete(created.id(), created.resourceVersion());
            status.setRollbackOnly();
        });
        Assertions.assertEquals(created.config(), service.list().getFirst().config());
        Assertions.assertEquals("first", secretRepository.resolve(secretId(created)).orElseThrow());
        Assertions.assertEquals(initialCount + 1, storedSecretCount());
    }

    @Test
    void concurrentRotationAndDeletionLeaveOnlyOwnedSecretEntries() throws Exception {
        int initialCount = storedSecretCount();
        var created = createWithToken("first");
        JsonNode replacement = configWithToken("second");
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var rotation = executor.submit(() -> {
                start.await();
                try {
                    service.update(created.id(), new UpdateMcpServerSettingCommand(
                            "github", "tools", true, replacement, created.resourceVersion()), actor());
                    return true;
                } catch (NotFoundException ex) {
                    return false;
                }
            });
            var deletion = executor.submit(() -> {
                start.await();
                try {
                    service.delete(created.id(), created.resourceVersion());
                    return true;
                } catch (ConflictException ex) {
                    return false;
                }
            });
            start.countDown();
            boolean rotated = rotation.get(20, TimeUnit.SECONDS);
            boolean deleted = deletion.get(20, TimeUnit.SECONDS);
            Assertions.assertNotEquals(rotated, deleted);
            if (deleted) {
                Assertions.assertTrue(service.list().isEmpty());
                Assertions.assertEquals(initialCount, storedSecretCount());
            } else {
                Assertions.assertEquals(2, secretRepository.findByServerId(created.id()).size());
                Assertions.assertEquals(initialCount + 2, storedSecretCount());
                Assertions.assertEquals("first", secretRepository.resolve(secretId(created)).orElseThrow());
                Assertions.assertEquals("second", secretRepository.resolve(secretId(service.list().getFirst())).orElseThrow());
            }
        }
    }

    private McpServerSettingRecord createWithToken(String token) throws Exception {
        return service.create(new CreateMcpServerSettingCommand("github", "tools", true, configWithToken(token)), actor());
    }

    private int storedSecretCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM secret_store_entries", Integer.class);
    }

    private JsonNode configWithToken(String value) throws Exception {
        return objectMapper.readTree("""
                {
                  "connection": { "type": "LOCAL_COMMAND", "command": "echo" },
                  "environment": [
                    { "name": "GITHUB_TOKEN", "value": { "kind": "SECRET", "value": "%s" } }
                  ]
                }
                """.formatted(value));
    }

    private UUID secretId(McpServerSettingRecord record) {
        return UUID.fromString(record.config()
                .path("environment")
                .get(0)
                .path("value")
                .path("secret_id")
                .asText());
    }

    private User actor() {
        User user = new User();
        user.setUsername("tester");
        return user;
    }
}
