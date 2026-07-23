package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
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

class McpRunSnapshotServiceTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void duplicateRefsDeduplicateInFirstOccurrenceOrder() {
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        repository.put(setting("github", "[]"));
        repository.put(setting("docs", "[]"));
        McpRunSnapshotService service = newService(repository);
        NodeModel node = NodeModel.builder()
                .id("ai")
                .type("ai")
                .mcpRefs(List.of("github", "github", "docs"))
                .build();
        FlowModel flow = FlowModel.builder()
                .codingAgent("codex")
                .nodes(List.of(node))
                .build();

        McpRunSnapshot snapshot = service.createSnapshot(flow, "codex", Map.of());

        Assertions.assertEquals(List.of("github", "docs"), snapshot.nodeBindings().get("ai").resolvedRefs());
        Assertions.assertTrue(snapshot.warnings().isEmpty());
    }

    @Test
    void missingRequiredEnvWarnsAndOmitsRef() {
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        repository.put(setting("github", "[\"GITHUB_TOKEN\"]"));
        McpRunSnapshotService service = newService(repository);
        NodeModel node = NodeModel.builder()
                .id("ai")
                .type("ai")
                .mcpRefs(List.of("github"))
                .build();
        FlowModel flow = FlowModel.builder()
                .codingAgent("codex")
                .nodes(List.of(node))
                .build();

        McpRunSnapshot snapshot = service.createSnapshot(flow, "codex", Map.of());

        Assertions.assertEquals(List.of(), snapshot.nodeBindings().get("ai").resolvedRefs());
        Assertions.assertEquals("MCP_REQUIRED_ENV_MISSING", snapshot.warnings().getFirst().code());
        Assertions.assertEquals("ai", snapshot.warnings().getFirst().nodeId());
        Assertions.assertEquals("github", snapshot.warnings().getFirst().mcpRef());
    }

    @Test
    void missingRefWarnsAndOmitsRef() {
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        McpRunSnapshotService service = newService(repository);
        NodeModel node = NodeModel.builder()
                .id("ai")
                .type("ai")
                .mcpRefs(List.of("github"))
                .build();
        FlowModel flow = FlowModel.builder()
                .codingAgent("codex")
                .nodes(List.of(node))
                .build();

        McpRunSnapshot snapshot = service.createSnapshot(flow, "codex", Map.of());

        Assertions.assertEquals(List.of(), snapshot.nodeBindings().get("ai").resolvedRefs());
        Assertions.assertEquals(List.of("github"), snapshot.nodeBindings().get("ai").skippedRefs());
        Assertions.assertEquals("MCP_REF_NOT_FOUND", snapshot.warnings().getFirst().code());
        Assertions.assertEquals("ai", snapshot.warnings().getFirst().nodeId());
        Assertions.assertEquals("github", snapshot.warnings().getFirst().mcpRef());
    }

    private McpRunSnapshotService newService(InMemoryMcpRepository repository) {
        return new McpRunSnapshotService(
                new McpSettingsResolver(repository, objectMapper),
                objectMapper,
                Clock.fixed(Instant.parse("2026-07-21T00:00:00Z"), ZoneOffset.UTC)
        );
    }

    private McpServerSettingEntity setting(String name, String requiredEnvJson) {
        return McpServerSettingEntity.builder()
                .id(UUID.randomUUID())
                .canonicalName(name)
                .enabled(true)
                .transport(McpTransport.STDIO)
                .configJson("{\"command\":\"npx\"}")
                .requiredEnvJson(requiredEnvJson)
                .createdAt(Instant.parse("2026-07-21T00:00:00Z"))
                .updatedAt(Instant.parse("2026-07-21T00:00:00Z"))
                .resourceVersion(0L)
                .build();
    }

    private static final class InMemoryMcpRepository implements McpServerSettingsRepository {
        private final Map<UUID, McpServerSettingEntity> saved = new LinkedHashMap<>();

        void put(McpServerSettingEntity entity) {
            saved.put(entity.getId(), entity);
        }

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
}
