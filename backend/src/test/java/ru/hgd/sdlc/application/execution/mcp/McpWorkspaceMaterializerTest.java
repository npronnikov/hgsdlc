package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.CodexMcpConfigRenderer;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.QwenMcpConfigRenderer;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

class McpWorkspaceMaterializerTest {
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @TempDir
    Path tempDir;

    @Test
    void materializesOnlyCurrentNodeResolvedRefs() throws Exception {
        McpRunSnapshot snapshot = new McpRunSnapshot(
                1,
                Instant.parse("2026-07-21T00:00:00Z"),
                Map.of(
                        "github", new McpRunSnapshot.Setting(
                                McpTransport.STDIO,
                                objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}"),
                                List.of()
                        ),
                        "docs", new McpRunSnapshot.Setting(
                                McpTransport.STDIO,
                                objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"docs-mcp\"}}"),
                                List.of()
                        )
                ),
                Map.of(
                        "a", new McpRunSnapshot.NodeBinding(List.of("github"), List.of("github"), List.of()),
                        "b", new McpRunSnapshot.NodeBinding(List.of("docs"), List.of("docs"), List.of())
                ),
                List.of()
        );
        RunEntity run = RunEntity.builder()
                .flowSnapshotJson("{}")
                .mcpSnapshotJson(objectMapper.writeValueAsString(snapshot))
                .build();
        McpWorkspaceMaterializer materializer = new McpWorkspaceMaterializer(
                objectMapper,
                List.of(new CodexMcpConfigRenderer())
        );

        RenderedMcpConfig rendered = materializer.materialize(
                run,
                FlowModel.builder().codingAgent("codex").build(),
                NodeModel.builder().id("a").type("ai").build(),
                tempDir,
                tempDir
        );

        String toml = Files.readString(tempDir.resolve(".codex-home/config.toml"));
        Assertions.assertTrue(toml.contains("[mcp_servers.github]"));
        Assertions.assertFalse(toml.contains("docs"));
        Assertions.assertTrue(rendered.additionalCliArgs().isEmpty());
    }

    @Test
    void materializesQwenSettingsIntoAgentWorkingRoot() throws Exception {
        Path runWorkspaceRoot = tempDir.resolve("run");
        Path projectRoot = runWorkspaceRoot.resolve("main");
        Files.createDirectories(projectRoot);
        McpRunSnapshot snapshot = new McpRunSnapshot(
                1,
                Instant.parse("2026-07-21T00:00:00Z"),
                Map.of("meta-skill-qwen-coder", new McpRunSnapshot.Setting(
                        McpTransport.STDIO,
                        objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\",\"args\":[\"-y\",\"github:Pkadelante/meta_skill_qwen_coder\"]}}"),
                        List.of()
                )),
                Map.of("ai-with-mcp", new McpRunSnapshot.NodeBinding(
                        List.of("meta-skill-qwen-coder"),
                        List.of("meta-skill-qwen-coder"),
                        List.of()
                )),
                List.of()
        );
        RunEntity run = RunEntity.builder()
                .flowSnapshotJson("{}")
                .mcpSnapshotJson(objectMapper.writeValueAsString(snapshot))
                .build();
        McpWorkspaceMaterializer materializer = new McpWorkspaceMaterializer(
                objectMapper,
                List.of(new QwenMcpConfigRenderer())
        );
        Files.createDirectories(runWorkspaceRoot.resolve(".qwen"));
        Files.writeString(runWorkspaceRoot.resolve(".qwen/settings.json"), """
                {
                  "model": "qwen3-coder",
                  "permissions": { "defaultMode": "acceptEdits" }
                }
                """);

        materializer.materialize(
                run,
                FlowModel.builder().codingAgent("qwen").build(),
                NodeModel.builder().id("ai-with-mcp").type("ai").build(),
                projectRoot,
                runWorkspaceRoot
        );

        Assertions.assertTrue(Files.exists(runWorkspaceRoot.resolve(".qwen/settings.json")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".qwen/settings.json")));
        String settingsJson = Files.readString(runWorkspaceRoot.resolve(".qwen/settings.json"));
        Assertions.assertTrue(settingsJson.contains("\"model\":\"qwen3-coder\""));
        Assertions.assertTrue(settingsJson.contains("\"permissions\""));
        Assertions.assertTrue(settingsJson.contains("\"mcpServers\""));
    }

    @Test
    void materializedConfigIncludesRequiredLaunchEnvironment() throws Exception {
        McpRunSnapshot snapshot = new McpRunSnapshot(
                1,
                Instant.parse("2026-07-21T00:00:00Z"),
                Map.of("github", new McpRunSnapshot.Setting(
                        McpTransport.STDIO,
                        objectMapper.readTree("""
                                {
                                  "connection": {
                                    "type": "LOCAL_COMMAND",
                                    "command": "npx"
                                  },
                                  "environment": [
                                    {
                                      "name": "GITHUB_TOKEN",
                                      "value": {
                                        "kind": "SECRET",
                                        "secret_id": "00000000-0000-0000-0000-000000000001"
                                      }
                                    }
                                  ]
                                }
                                """),
                        List.of("GITHUB_TOKEN")
                )),
                Map.of("ai-with-mcp", new McpRunSnapshot.NodeBinding(List.of("github"), List.of("github"), List.of())),
                List.of()
        );
        RunEntity run = RunEntity.builder()
                .mcpSnapshotJson(objectMapper.writeValueAsString(snapshot))
                .build();
        McpWorkspaceMaterializer materializer = new McpWorkspaceMaterializer(
                objectMapper,
                List.of(new QwenMcpConfigRenderer()),
                secretId -> "00000000-0000-0000-0000-000000000001".equals(secretId.toString())
                        ? java.util.Optional.of("secret")
                        : java.util.Optional.empty()
        );

        RenderedMcpConfig rendered = materializer.materialize(
                run,
                FlowModel.builder().codingAgent("qwen").build(),
                NodeModel.builder().id("ai-with-mcp").type("ai").build(),
                tempDir,
                tempDir
        );

        Assertions.assertEquals(Map.of("GITHUB_TOKEN", "secret"), rendered.environment());
        Assertions.assertFalse(rendered.fingerprint().isBlank());
    }

    @Test
    void materializesCodexConfigIntoAgentWorkingRoot() throws Exception {
        Path runWorkspaceRoot = tempDir.resolve("run");
        Path projectRoot = runWorkspaceRoot.resolve("main");
        Files.createDirectories(projectRoot);
        McpRunSnapshot snapshot = new McpRunSnapshot(
                1,
                Instant.parse("2026-07-21T00:00:00Z"),
                Map.of("github", new McpRunSnapshot.Setting(
                        McpTransport.STDIO,
                        objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\",\"args\":[\"-y\",\"@modelcontextprotocol/server-github\"]}}"),
                        List.of()
                )),
                Map.of("ai-with-mcp", new McpRunSnapshot.NodeBinding(
                        List.of("github"),
                        List.of("github"),
                        List.of()
                )),
                List.of()
        );
        RunEntity run = RunEntity.builder()
                .flowSnapshotJson("{}")
                .mcpSnapshotJson(objectMapper.writeValueAsString(snapshot))
                .build();
        McpWorkspaceMaterializer materializer = new McpWorkspaceMaterializer(
                objectMapper,
                List.of(new CodexMcpConfigRenderer())
        );

        RenderedMcpConfig rendered = materializer.materialize(
                run,
                FlowModel.builder().codingAgent("codex").build(),
                NodeModel.builder().id("ai-with-mcp").type("ai").build(),
                projectRoot,
                runWorkspaceRoot
        );

        Assertions.assertTrue(Files.exists(runWorkspaceRoot.resolve(".codex-home/config.toml")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".codex-home/config.toml")));
        Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve(".codex/config.toml")));
        Assertions.assertTrue(rendered.additionalCliArgs().isEmpty());
    }
}
