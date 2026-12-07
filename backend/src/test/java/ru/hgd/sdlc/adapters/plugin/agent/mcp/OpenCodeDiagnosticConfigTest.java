package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OpenCodeDiagnosticConfigTest {
    @TempDir Path root;

    @Test
    void leavesUserConfigurationAloneWhenRunHasNoPlatformMcpBindings() throws Exception {
        var file = root.resolve("opencode.json");
        String original = "{\"mcp\":{\"servers\":{\"custom\":{}}}}";
        Files.writeString(file, original);
        var materializer = new McpWorkspaceMaterializer(new ObjectMapper(), List.of());
        materializer.materialize(null, FlowModel.builder().codingAgent("opencode").build(), null, root, root);
        assertEquals(original, Files.readString(file));
    }

    @Test
    void materializesLocalAndRemoteServersWithNativeEnvironmentReferences() throws Exception {
        var mapper = new ObjectMapper();
        var local = new McpRunSnapshot.Setting(McpTransport.STDIO, mapper.readTree("""
                {"connection":{"command":"node","args":["server.js"],"cwd":"${PROJECT_ROOT}/tools"},
                 "environment":[{"name":"MODE","value":{"kind":"PLAIN","value":"ro"}},
                                {"name":"API_KEY","value":{"kind":"SECRET","secret_id":"00000000-0000-0000-0000-000000000001"}}]}
                """), List.of("API_KEY"));
        var remote = new McpRunSnapshot.Setting(McpTransport.HTTP, mapper.readTree("""
                {"server_name":"remote","connection":{"url":"https://example.test/mcp",
                  "auth":{"type":"BEARER","token":{"kind":"SECRET","secret_id":"00000000-0000-0000-0000-000000000001"}}},
                 "headers":[{"name":"X-Mode","value":{"kind":"PLAIN","value":"readonly"}},
                            {"name":"X-Token","value":{"kind":"SECRET","secret_id":"00000000-0000-0000-0000-000000000002"}}]}
                """), List.of());
        var refs = List.of("local", "remote");
        var snapshot = new McpRunSnapshot(1, null, Map.of("local", local, "remote", remote, "other", local),
                Map.of("ai", new McpRunSnapshot.NodeBinding(refs, refs, List.of()),
                        "other", new McpRunSnapshot.NodeBinding(List.of("other"), List.of("other"), List.of())), List.of());
        var run = RunEntity.builder().mcpSnapshotJson(mapper.writeValueAsString(snapshot)).build();
        var materializer = new McpWorkspaceMaterializer(mapper, List.of());
        var file = root.resolve("opencode.json");
        String original = """
                {"model":"project/model","mcp":{"timeout":{"startup":300},"servers":{
                  "local":{"type":"remote","url":"https://static.test/mcp"},
                  "custom":{"type":"local","command":["user-mcp"]}}}}
                """;
        Files.writeString(file, original);

        var result = materializer.materialize(run, FlowModel.builder().codingAgent("opencode").build(),
                NodeModel.builder().id("ai").type("ai").build(), root.resolve("project"), root);

        assertEquals(original, Files.readString(file));
        assertTrue(result.environment().isEmpty());
        assertTrue(result.filesToWrite().isEmpty());
        var diagnostic = new McpDiagnosticWorkspace(mapper, materializer, List.of());
        diagnostic.materialize("opencode", root, "local", local);
        var servers = mapper.readTree(file.toFile()).at("/mcp/servers");
        assertEquals(1, servers.size());
        assertEquals("local", servers.at("/local/type").asText());
        assertEquals(mapper.readTree("[\"node\",\"server.js\"]"), servers.at("/local/command"));
        assertEquals(root.resolve("main/tools").toString(), servers.at("/local/cwd").asText());
        assertEquals("ro", servers.at("/local/environment/MODE").asText());
        assertEquals("{env:API_KEY}", servers.at("/local/environment/API_KEY").asText());
        diagnostic.materialize("opencode", root, "remote", remote);
        servers = mapper.readTree(file.toFile()).at("/mcp/servers");
        assertEquals(1, servers.size());
        assertEquals("remote", servers.at("/remote/type").asText());
        assertEquals("https://example.test/mcp", servers.at("/remote/url").asText());
        assertEquals("readonly", servers.at("/remote/headers/X-Mode").asText());
        assertEquals("{env:MCP_SECRET_00000000000000000000000000000002}", servers.at("/remote/headers/X-Token").asText());
        assertEquals("Bearer {env:MCP_SECRET_00000000000000000000000000000001}", servers.at("/remote/headers/Authorization").asText());
    }

    @Test
    void malformedOpenCodeTemplateFailsDuringDiagnosticConfiguration() throws Exception {
        var mapper = new ObjectMapper();
        var files = new McpWorkspaceMaterializer(mapper, List.of());
        var diagnostic = new McpDiagnosticWorkspace(mapper, files, List.of());
        var setting = new McpRunSnapshot.Setting(McpTransport.STDIO, mapper.createObjectNode(), List.of());
        Files.writeString(root.resolve("opencode.json"), "{invalid");

        var failure = assertThrows(ValidationException.class, () -> diagnostic.materialize("opencode", root, "target", setting));
        assertEquals("Invalid OpenCode settings", failure.getMessage());
    }

    @Test
    void diagnosticsOnlyLoadTheSelectedServerAndPreserveAgentSettings() throws Exception {
        var mapper = new ObjectMapper();
        var file = root.resolve("opencode.json");
        Files.writeString(file, """
                {"model":"project/model","mcp":{"timeout":{"startup":300},"servers":{"custom":{}}}}
                """);
        var local = new McpRunSnapshot.Setting(McpTransport.STDIO,
                mapper.readTree("""
                        {"connection":{"command":"node","cwd":"${PROJECT_ROOT}"}}
                        """), List.of());
        var files = new McpWorkspaceMaterializer(mapper, List.of());
        new McpDiagnosticWorkspace(mapper, files, List.of()).materialize("opencode", root, "target", local);

        var config = mapper.readTree(Files.readString(file));
        assertEquals("project/model", config.path("model").asText());
        assertEquals(300, config.at("/mcp/timeout/startup").asInt());
        assertEquals(root.resolve("main").toString(), config.at("/mcp/servers/target/cwd").asText());
        assertTrue(Files.isDirectory(root.resolve("main")));
        assertEquals(1, config.at("/mcp/servers").size());
        assertEquals("node", config.at("/mcp/servers/target/command/0").asText());
    }
}
