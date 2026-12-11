package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.CodexMcpConfigRenderer;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.QwenMcpConfigRenderer;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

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

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "not-a-uuid",
            "00000000-0000-0000-0000-000000000099"
    })
    void unavailableSnapshotSecretFailsBeforeConfigIsWritten(String secretId) throws Exception {
        String idField = secretId.isBlank() ? "" : ", \"secret_id\": \"" + secretId + "\"";
        McpRunSnapshot snapshot = new McpRunSnapshot(
                1,
                Instant.parse("2026-07-21T00:00:00Z"),
                Map.of("foo-bar", new McpRunSnapshot.Setting(
                        McpTransport.HTTP,
                        objectMapper.readTree("""
                                {
                                  "server_name": "foo-bar",
                                  "connection": {
                                    "type": "REMOTE_ENDPOINT",
                                    "url": "https://mcp.example.com",
                                    "auth": {
                                      "type": "BEARER",
                                      "token": { "kind": "SECRET" %s }
                                    }
                                  }
                                }
                                """.formatted(idField)),
                        List.of()
                )),
                Map.of("ai", new McpRunSnapshot.NodeBinding(
                        List.of("foo-bar"),
                        List.of("foo-bar"),
                        List.of()
                )),
                List.of()
        );
        RunEntity run = RunEntity.builder()
                .mcpSnapshotJson(objectMapper.writeValueAsString(snapshot))
                .build();
        McpWorkspaceMaterializer materializer = new McpWorkspaceMaterializer(
                objectMapper,
                List.of(new QwenMcpConfigRenderer()),
                ignored -> Optional.empty()
        );

        ru.hgd.sdlc.domain.shared.ValidationException ex = Assertions.assertThrows(
                ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> materializer.materialize(
                        run,
                        FlowModel.builder().codingAgent("qwen").build(),
                        NodeModel.builder().id("ai").type("ai").build(),
                        tempDir,
                        tempDir
                )
        );

        Assertions.assertTrue(ex.getMessage().contains("foo-bar"));
        Assertions.assertTrue(ex.getMessage().contains("auth:bearer"));
        Assertions.assertFalse(Files.exists(tempDir.resolve(".qwen/settings.json")));
    }

    @Test
    void normalizedServerNameCollisionKeepsHttpSecretsIsolated() throws Exception {
        McpRunSnapshot snapshot = new McpRunSnapshot(
                1,
                Instant.parse("2026-07-21T00:00:00Z"),
                Map.of(
                        "foo-bar", httpBearerSetting("foo-bar", "00000000-0000-0000-0000-000000000001"),
                        "foo_bar", httpBearerSetting("foo_bar", "00000000-0000-0000-0000-000000000002")
                ),
                Map.of("ai", new McpRunSnapshot.NodeBinding(
                        List.of("foo-bar", "foo_bar"),
                        List.of("foo-bar", "foo_bar"),
                        List.of()
                )),
                List.of()
        );
        RunEntity run = RunEntity.builder()
                .mcpSnapshotJson(objectMapper.writeValueAsString(snapshot))
                .build();
        McpWorkspaceMaterializer materializer = new McpWorkspaceMaterializer(
                objectMapper,
                List.of(new QwenMcpConfigRenderer()),
                secretId -> Optional.of(switch (secretId.toString()) {
                    case "00000000-0000-0000-0000-000000000001" -> "first-secret";
                    case "00000000-0000-0000-0000-000000000002" -> "second-secret";
                    default -> throw new AssertionError("Unexpected secret id: " + secretId);
                })
        );

        RenderedMcpConfig rendered = materializer.materialize(
                run,
                FlowModel.builder().codingAgent("qwen").build(),
                NodeModel.builder().id("ai").type("ai").build(),
                tempDir,
                tempDir
        );

        Assertions.assertEquals(Map.of(
                "MCP_SECRET_00000000000000000000000000000001", "first-secret",
                "MCP_SECRET_00000000000000000000000000000002", "second-secret"
        ), rendered.environment());
        String settingsJson = Files.readString(tempDir.resolve(".qwen/settings.json"));
        Assertions.assertTrue(settingsJson.contains("${MCP_SECRET_00000000000000000000000000000001}"));
        Assertions.assertTrue(settingsJson.contains("${MCP_SECRET_00000000000000000000000000000002}"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void codexSharesAnEnvironmentNameOnlyForMatchingSecretValues(boolean sameValue) throws Exception {
        var refs = List.of("docs", "tickets");
        var settings = new LinkedHashMap<String, McpRunSnapshot.Setting>();
        for (String ref : refs) {
            var config = objectMapper.createObjectNode();
            config.putObject("connection").put("type", "LOCAL_COMMAND").put("command", "example");
            config.putArray("environment").addObject().put("name", "API_TOKEN").putObject("value")
                    .put("kind", "SECRET").put("secret_id", UUID.randomUUID().toString());
            settings.put(ref, new McpRunSnapshot.Setting(McpTransport.STDIO, config, List.of("API_TOKEN")));
        }
        var snapshot = new McpRunSnapshot(1, null, settings,
                Map.of("ai", new McpRunSnapshot.NodeBinding(refs, refs, List.of())), List.of());
        var run = RunEntity.builder().mcpSnapshotJson(objectMapper.writeValueAsString(snapshot)).build();
        var materializer = new McpWorkspaceMaterializer(objectMapper, List.of(new CodexMcpConfigRenderer()),
                id -> Optional.of(sameValue ? "shared" : "fixture-" + id));
        var flow = FlowModel.builder().codingAgent("codex").build();
        var node = NodeModel.builder().id("ai").type("ai").build();
        if (sameValue) {
            var rendered = materializer.materialize(run, flow, node, tempDir, tempDir);
            Assertions.assertEquals(Map.of("API_TOKEN", "shared"), rendered.environment());
        } else {
            var error = Assertions.assertThrows(ValidationException.class,
                    () -> materializer.materialize(run, flow, node, tempDir, tempDir));
            Assertions.assertTrue(error.getMessage().contains("API_TOKEN"));
            Assertions.assertFalse(error.getMessage().contains("fixture-"));
            Assertions.assertFalse(Files.exists(tempDir.resolve(".codex-home/config.toml")));
        }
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

    private McpRunSnapshot.Setting httpBearerSetting(String serverName, String secretId) throws Exception {
        return new McpRunSnapshot.Setting(
                McpTransport.HTTP,
                objectMapper.readTree("""
                        {
                          "server_name": "%s",
                          "connection": {
                            "type": "REMOTE_ENDPOINT",
                            "url": "https://mcp.example.com/%s",
                            "auth": {
                              "type": "BEARER",
                              "token": { "kind": "SECRET", "secret_id": "%s" }
                            }
                          }
                        }
                        """.formatted(serverName, serverName, secretId)),
                List.of()
        );
    }
}
