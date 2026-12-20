package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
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
