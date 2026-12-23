package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class McpSettingsServiceTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final InMemorySecretStore secretStore = new InMemorySecretStore();

    @Test
    void dropsDisabledBearerOnSaveAndWhenReadingLegacyConfig() throws Exception {
        var servers = new InMemoryMcpRepository();
        var secrets = new InMemoryMcpSecretRepository();
        var service = new McpSettingsService(servers, secrets, secretStore, objectMapper, new McpSettingsNormalizer(),
                new McpSettingsValidator(), new McpSecretNameExtractor());
        var config = objectMapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.test/mcp",
                 "auth":{"type":"NONE","token":{"kind":"SECRET","value":"unused"}}}}
                """);
        var saved = service.create(new CreateMcpServerSettingCommand("demo", null, true, config), actor());
        var entity = servers.saved.get(saved.id());
        Assertions.assertFalse(entity.getConfigJson().contains("token"));
        Assertions.assertTrue(secrets.saved.isEmpty());
        entity.setConfigJson(config.toString());
        Assertions.assertTrue(service.list().getFirst().config().at("/connection/auth/token").isMissingNode());
    }

    @Test
    void normalizesBearerKindBeforeStoringAndReturningConfig() throws Exception {
        var servers = new InMemoryMcpRepository();
        var secrets = new InMemoryMcpSecretRepository();
        var service = new McpSettingsService(servers, secrets, secretStore, objectMapper, new McpSettingsNormalizer(),
                new McpSettingsValidator(), new McpSecretNameExtractor());
        var config = objectMapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":" secret ","value":"  fixture  "}}}}
                """);
        var saved = service.create(new CreateMcpServerSettingCommand("demo", null, true, config), actor());
        Assertions.assertEquals("SECRET", saved.config().at("/connection/auth/token/kind").asText());
        Assertions.assertTrue(saved.config().at("/connection/auth/token/secret_id").isTextual());
        Assertions.assertFalse(servers.saved.get(saved.id()).getConfigJson().contains("fixture"));
        Assertions.assertFalse(service.list().getFirst().config().toString().contains("fixture"));
        Assertions.assertEquals("  fixture  ", secrets.resolve(secrets.saved.keySet().iterator().next()).orElseThrow());
        Assertions.assertEquals(" secret ", config.at("/connection/auth/token/kind").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ENV_CONFLICT", "HEADER_CONFLICT"})
    void rejectsConflictsBeforeCreateOrUpdateWritesSecrets(String code) throws Exception {
        var servers = new InMemoryMcpRepository();
        var secrets = new InMemoryMcpSecretRepository();
        var service = new McpSettingsService(servers, secrets, secretStore, objectMapper, new McpSettingsNormalizer(),
                new McpSettingsValidator(), new McpSecretNameExtractor());
        var invalid = objectMapper.readTree(code.equals("ENV_CONFLICT") ? """
                {"connection":{"type":"LOCAL_COMMAND","command":"demo"},
                 "environment":[{"name":"TOKEN","value":{"kind":"SECRET","value":"one"}},
                                {"name":" TOKEN ","value":{"kind":"PLAIN","value":"two"}}]}
                """ : """
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":"SECRET","value":"one"}}},
                 "headers":[{"name":" authorization ","value":{"kind":"PLAIN","value":"two"}}]}
                """);
        var create = new CreateMcpServerSettingCommand("demo", null, true, invalid);
        Assertions.assertEquals(code, Assertions.assertThrows(McpValidationException.class,
                () -> service.create(create, actor())).code());
        Assertions.assertTrue(servers.saved.isEmpty());
        var valid = objectMapper.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"demo","cwd":"${PROJECT_ROOT}/tools"}}
                """);
        var saved = service.create(new CreateMcpServerSettingCommand("demo", null, true, valid), actor());
        var update = new UpdateMcpServerSettingCommand("demo", null, true, invalid, 0L);
        Assertions.assertEquals(code, Assertions.assertThrows(McpValidationException.class,
                () -> service.update(saved.id(), update, actor())).code());
        Assertions.assertEquals(saved.config(), service.list().getFirst().config());
        Assertions.assertTrue(secrets.saved.isEmpty());
    }

    @Test
    void createStoresSecretEnvironmentValuesAsSecretIds() throws Exception {
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        InMemoryMcpSecretRepository secretRepository = new InMemoryMcpSecretRepository();
        McpSettingsService service = new McpSettingsService(
                repository,
                secretRepository,
                secretStore,
                objectMapper,
                new McpSettingsNormalizer(),
                new McpSettingsValidator(),
                new McpSecretNameExtractor(),
                Clock.fixed(Instant.parse("2026-07-21T00:00:00Z"), ZoneOffset.UTC)
        );

        McpServerSettingRecord created = service.create(new CreateMcpServerSettingCommand(
                "GitHub",
                "GitHub tools",
                true,
                objectMapper.readTree("""
                        {
                          "connection": {
                            "type": "LOCAL_COMMAND",
                            "command": "npx",
                            "args": ["-y", "@modelcontextprotocol/server-github"],
                            "cwd": "${PROJECT_ROOT}"
                          },
                          "environment": [
                            {
                              "name": "GITHUB_TOKEN",
                              "value": {
                                "kind": " SECRET ",
                                "value": "ghp_secret"
                              }
                            },
                            {
                              "name": "LOG_LEVEL",
                              "value": {
                                "kind": "PLAIN",
                                "value": "info"
                              }
                            }
                          ]
                        }
                        """)
        ), actor());

        Assertions.assertEquals("github", created.canonicalName());
        Assertions.assertEquals(McpTransport.STDIO, created.transport());
        Assertions.assertEquals(List.of("GITHUB_TOKEN"), created.requiredEnv());
        String secretRef = secretRepository.saved.values().iterator().next().getSecretRef();
        Assertions.assertNotEquals("ghp_secret", secretRef);
        Assertions.assertEquals("ghp_secret", new String(secretStore.resolve(secretRef), StandardCharsets.UTF_8));

        String storedConfig = repository.saved.get(created.id()).getConfigJson();
        Assertions.assertFalse(storedConfig.contains("ghp_secret"));
        Assertions.assertTrue(objectMapper.readTree(storedConfig)
                .path("environment").get(0).path("value").hasNonNull("secret_id"));
        Assertions.assertFalse(created.config().path("environment").get(0).path("value").has("configured"));
        Assertions.assertFalse(created.config().path("environment").get(0).path("value").has("value"));
    }

    @Test
    void savingFirstCannotBypassDiagnosticOriginValidation() throws Exception {
        var servers = new InMemoryMcpRepository();
        var secrets = new InMemoryMcpSecretRepository();
        var service = new McpSettingsService(servers, secrets, secretStore, objectMapper, new McpSettingsNormalizer(),
                new McpSettingsValidator(), new McpSecretNameExtractor());
        var config = objectMapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":"SECRET","value":"fixture"}}}}
                """);
        var saved = service.create(new CreateMcpServerSettingCommand("demo", null, true, config), actor());
        var changed = saved.config();
        changed.withObject("/connection").put("url", "https://other.test/mcp");
        var edit = new UpdateMcpServerSettingCommand("demo", null, true, changed, 0L);
        var error = Assertions.assertThrows(McpValidationException.class, () -> service.update(saved.id(), edit, actor()));
        Assertions.assertEquals("NEW_SECRET_REQUIRED", error.code());
    }

    @Test
    void descriptionEditKeepsLegacyHttpFieldsAndStoredHeaderBinding() throws Exception {
        var servers = new InMemoryMcpRepository();
        var secrets = new InMemoryMcpSecretRepository();
        var service = new McpSettingsService(servers, secrets, secretStore, objectMapper, new McpSettingsNormalizer(),
                new McpSettingsValidator(), new McpSecretNameExtractor());
        var config = objectMapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.test/mcp"},
                 "headers":[{"name":"X-Key","value":{"kind":"SECRET","value":"fixture"}}]}
                """);
        var saved = service.create(new CreateMcpServerSettingCommand("demo", null, true, config), actor());
        var legacy = saved.config();
        legacy.withObject("/connection").put("httpUrl", "https://legacy.test/mcp");
        legacy.withObject("/headers/0").put("name", " X-Key ");
        servers.saved.get(saved.id()).setConfigJson(legacy.toString());
        var edit = new UpdateMcpServerSettingCommand("demo", "edited", true, service.list().getFirst().config(), 0L);
        Assertions.assertEquals(legacy, service.update(saved.id(), edit, actor()).config());
        Assertions.assertEquals(1, secrets.saved.size());
    }

    @Test
    void descriptionEditLeavesPlainBearerUntouched() throws Exception {
        var servers = new InMemoryMcpRepository();
        var secrets = new InMemoryMcpSecretRepository();
        var service = new McpSettingsService(servers, secrets, secretStore, objectMapper, new McpSettingsNormalizer(),
                new McpSettingsValidator(), new McpSecretNameExtractor());
        var config = objectMapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":"PLAIN","value":"plain-text"}}}}
                """);
        var saved = service.create(new CreateMcpServerSettingCommand("demo", null, true, config), actor());
        var draft = service.list().getFirst().config();
        var edited = service.update(saved.id(), new UpdateMcpServerSettingCommand("demo", "edited", true, draft, 0L), actor());
        Assertions.assertEquals(config.at("/connection"), edited.config().at("/connection"));
        Assertions.assertTrue(secrets.saved.isEmpty());
    }

    @Test
    void updateRejectsStaleResourceVersion() throws Exception {
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        McpSettingsService service = new McpSettingsService(
                repository,
                new InMemoryMcpSecretRepository(),
                secretStore,
                objectMapper,
                new McpSettingsNormalizer(),
                new McpSettingsValidator(),
                new McpSecretNameExtractor(),
                Clock.fixed(Instant.parse("2026-07-21T00:00:00Z"), ZoneOffset.UTC)
        );
        McpServerSettingRecord created = service.create(new CreateMcpServerSettingCommand(
                "github",
                "GitHub tools",
                true,
                objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}")
        ), actor());
        repository.saved.get(created.id()).setResourceVersion(3L);

        ConflictException ex = Assertions.assertThrows(ConflictException.class, () -> service.update(
                created.id(),
                new UpdateMcpServerSettingCommand(
                        "github",
                        "updated",
                        true,
                        objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"node\"}}"),
                        2L
                ),
                actor()
        ));

        Assertions.assertEquals("resource_version mismatch", ex.getMessage());
        Assertions.assertEquals("npx", objectMapper.readTree(repository.saved.get(created.id()).getConfigJson()).path("connection").path("command").asText());
    }

    @Test
    void sameNameMayExistInGlobalAndProjectsButCrudStaysScoped() throws Exception {
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        McpSettingsService service = new McpSettingsService(
                repository, new InMemoryMcpSecretRepository(), secretStore, objectMapper,
                new McpSettingsNormalizer(), new McpSettingsValidator(), new McpSecretNameExtractor(),
                Clock.fixed(Instant.parse("2026-07-21T00:00:00Z"), ZoneOffset.UTC));
        UUID projectA = UUID.randomUUID();
        UUID projectB = UUID.randomUUID();
        var command = new CreateMcpServerSettingCommand("github", "tools", true,
                objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}"));

        McpServerSettingRecord global = service.create(command, actor());
        McpServerSettingRecord localA = service.create(projectA, command, actor());
        McpServerSettingRecord localB = service.create(projectB, command, actor());

        Assertions.assertEquals(1, service.list().size());
        Assertions.assertEquals(2, service.listForProject(projectA).size());
        Assertions.assertEquals(projectA, localA.projectId());
        Assertions.assertEquals(projectB, localB.projectId());
        Assertions.assertThrows(NotFoundException.class, () -> service.delete(localA.id(), localA.resourceVersion()));
        Assertions.assertThrows(NotFoundException.class,
                () -> service.delete(projectB, localA.id(), localA.resourceVersion()));
        Assertions.assertThrows(NotFoundException.class,
                () -> service.setEnabled(projectA, global.id(), false, global.resourceVersion(), actor()));
    }

    @Test
    void projectCannotReuseGlobalSecretId() throws Exception {
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        InMemoryMcpSecretRepository secrets = new InMemoryMcpSecretRepository();
        McpSettingsService service = new McpSettingsService(repository, secrets, secretStore, objectMapper,
                new McpSettingsNormalizer(), new McpSettingsValidator(), new McpSecretNameExtractor(),
                Clock.fixed(Instant.parse("2026-07-21T00:00:00Z"), ZoneOffset.UTC));
        McpServerSettingRecord global = service.create(new CreateMcpServerSettingCommand(
                "github", "global", true, objectMapper.readTree("""
                        {"connection":{"type":"LOCAL_COMMAND","command":"npx"},
                         "environment":[{"name":"TOKEN","value":{"kind":"SECRET","value":"global-token"}}]}
                        """)), actor());
        String secretId = global.config().path("environment").get(0).path("value").path("secret_id").asText();
        var copied = new CreateMcpServerSettingCommand("github", "local", true, objectMapper.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"npx"},
                 "environment":[{"name":"TOKEN","value":{"kind":"SECRET","secret_id":"%s"}}]}
                """.formatted(secretId)));

        ValidationException error = Assertions.assertThrows(ValidationException.class,
                () -> service.create(UUID.randomUUID(), copied, actor()));
        Assertions.assertTrue(error.getMessage().contains("does not belong"));
    }

    private User actor() {
        User user = new User();
        user.setUsername("tester");
        return user;
    }

    private static final class InMemoryMcpRepository implements McpServerSettingsRepository {
        private final Map<UUID, McpServerSettingEntity> saved = new LinkedHashMap<>();

        @Override
        public List<McpServerSettingEntity> findAll() {
            return new ArrayList<>(saved.values());
        }

        @Override
        public Optional<McpServerSettingEntity> findById(UUID id) {
            return Optional.ofNullable(saved.get(id));
        }

        @Override
        public Optional<McpServerSettingEntity> lockById(UUID id) {
            return findById(id);
        }

        @Override
        public Optional<McpServerSettingEntity> findByCanonicalName(String canonicalName) {
            return saved.values().stream()
                    .filter(entity -> entity.getCanonicalName().equalsIgnoreCase(canonicalName))
                    .findFirst();
        }

        @Override
        public McpServerSettingEntity save(McpServerSettingEntity entity) {
            if (entity.getResourceVersion() == null) {
                entity.setResourceVersion(0L);
            }
            saved.put(entity.getId(), entity);
            return entity;
        }

        @Override
        public void flush() {
        }

        @Override
        public void deleteById(UUID id) {
            saved.remove(id);
        }
    }

    private final class InMemoryMcpSecretRepository implements McpServerSecretRepository {
        private final Map<UUID, McpServerSecretEntity> saved = new LinkedHashMap<>();

        @Override
        public Optional<McpServerSecretEntity> findById(UUID id) {
            return Optional.ofNullable(saved.get(id));
        }

        @Override
        public Optional<String> resolve(UUID id) {
            return findById(id).map(McpServerSecretEntity::getSecretRef)
                    .map(ref -> new String(secretStore.resolve(ref), StandardCharsets.UTF_8));
        }

        @Override
        public List<McpServerSecretEntity> findByServerId(UUID serverId) {
            return saved.values().stream()
                    .filter(secret -> secret.getServerId().equals(serverId))
                    .toList();
        }

        @Override
        public McpServerSecretEntity save(McpServerSecretEntity entity) {
            saved.put(entity.getId(), entity);
            return entity;
        }

        @Override
        public void deleteByServerId(UUID serverId) {
            saved.values().removeIf(secret -> secret.getServerId().equals(serverId));
        }

        @Override
        public void flush() {
        }
    }

    private static final class InMemorySecretStore implements SecretStorePort {
        private final Map<String, byte[]> values = new LinkedHashMap<>();

        @Override
        public String store(byte[] value) {
            String ref = "test://" + UUID.randomUUID();
            values.put(ref, value.clone());
            return ref;
        }

        @Override
        public byte[] resolve(String reference) {
            return values.get(reference).clone();
        }

        @Override
        public void delete(String reference) {
            values.remove(reference);
        }
    }
}
