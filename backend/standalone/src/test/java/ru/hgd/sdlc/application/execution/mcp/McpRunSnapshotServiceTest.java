package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.execution.result.McpRefIssue;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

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
    void managedSecretEnvironmentDoesNotRequireLaunchEnv() {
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

        Assertions.assertEquals(List.of("github"), snapshot.nodeBindings().get("ai").resolvedRefs());
        Assertions.assertTrue(snapshot.warnings().isEmpty());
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

    @Test
    void projectSettingOverridesGlobalOnlyInItsProject() {
        UUID projectA = UUID.randomUUID();
        UUID projectB = UUID.randomUUID();
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        McpServerSettingEntity global = setting("github", "[]");
        McpServerSettingEntity local = setting("github", "[]");
        local.setProjectId(projectA);
        local.setConfigJson("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"uvx\"}}");
        repository.put(global);
        repository.put(local);
        McpRunSnapshotService service = newService(repository);
        FlowModel flow = flowWithRef("github");

        McpRunSnapshot snapshotA = service.createSnapshot(projectA, flow, "codex", Map.of());
        McpRunSnapshot snapshotB = service.createSnapshot(projectB, flow, "codex", Map.of());

        Assertions.assertEquals("uvx", snapshotA.settings().get("github").config().path("connection").path("command").asText());
        Assertions.assertEquals("npx", snapshotB.settings().get("github").config().path("connection").path("command").asText());
    }

    @Test
    void disabledProjectSettingBlocksGlobalFallback() {
        UUID project = UUID.randomUUID();
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        repository.put(setting("github", "[]"));
        McpServerSettingEntity local = setting("github", "[]");
        local.setProjectId(project);
        local.setEnabled(false);
        repository.put(local);

        ValidationException error = Assertions.assertThrows(ValidationException.class,
                () -> newService(repository).createSnapshot(project, flowWithRef("github"), "codex", Map.of()));

        Assertions.assertTrue(error.getMessage().contains("MCP_REF_DISABLED"));
    }

    @Test
    void projectOnlyServerIsUnavailableInAnotherProject() {
        UUID project = UUID.randomUUID();
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        McpServerSettingEntity local = setting("github", "[]");
        local.setProjectId(project);
        repository.put(local);

        ValidationException error = Assertions.assertThrows(ValidationException.class,
                () -> newService(repository).createSnapshot(UUID.randomUUID(), flowWithRef("github"), "codex", Map.of()));

        Assertions.assertTrue(error.getMessage().contains("MCP_REF_NOT_FOUND"));
    }

    @Test
    void preflightReportsEveryUnavailableRefWithTheSameProjectRulesAsLaunch() {
        UUID project = UUID.randomUUID();
        InMemoryMcpRepository repository = new InMemoryMcpRepository();
        repository.put(setting("enabled", "[]"));
        McpServerSettingEntity disabled = setting("disabled", "[]");
        disabled.setProjectId(project);
        disabled.setEnabled(false);
        repository.put(disabled);
        McpServerSettingEntity invalid = setting("invalid", "[]");
        invalid.setConfigJson("not json");
        repository.put(invalid);
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().id("first").type("ai")
                        .mcpRefs(List.of("ENABLED", "Missing", "missing", "disabled")).build(),
                NodeModel.builder().id("second").type("ai").mcpRefs(List.of("invalid")).build(),
                NodeModel.builder().id("command").type("command").mcpRefs(List.of("other")).build()
        )).build();

        Assertions.assertEquals(List.of(
                new McpRefIssue("first", "missing", "MCP_REF_NOT_FOUND"),
                new McpRefIssue("first", "disabled", "MCP_REF_DISABLED"),
                new McpRefIssue("second", "invalid", "MCP_REF_NOT_FOUND")
        ), newService(repository).checkAvailability(project, flow));
    }

    private FlowModel flowWithRef(String ref) {
        return FlowModel.builder().codingAgent("codex").nodes(List.of(
                NodeModel.builder().id("ai").type("ai").mcpRefs(List.of(ref)).build())).build();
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
                .configJson("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}")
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
