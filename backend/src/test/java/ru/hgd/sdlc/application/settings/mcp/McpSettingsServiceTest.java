package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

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

    @Test
    void createNormalizesNameAndStoresRequiredEnvJson() throws Exception {
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        McpSettingsService service = new McpSettingsService(
                repository,
                objectMapper,
                new McpSettingsNormalizer(),
                new McpSettingsValidator(),
                new McpRequiredEnvExtractor(),
                Clock.fixed(Instant.parse("2026-07-21T00:00:00Z"), ZoneOffset.UTC)
        );

        McpServerSettingRecord created = service.create(new CreateMcpServerSettingCommand(
                "GitHub",
                "GitHub tools",
                true,
                McpTransport.STDIO,
                objectMapper.readTree("{\"command\":\"npx\",\"env_vars\":[\"GITHUB_TOKEN\"]}")
        ), actor());

        Assertions.assertEquals("github", created.canonicalName());
        Assertions.assertEquals(List.of("GITHUB_TOKEN"), created.requiredEnv());
        Assertions.assertEquals("[\"GITHUB_TOKEN\"]", repository.saved.get(created.id()).getRequiredEnvJson());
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
        public void deleteById(UUID id) {
            saved.remove(id);
        }
    }
}
