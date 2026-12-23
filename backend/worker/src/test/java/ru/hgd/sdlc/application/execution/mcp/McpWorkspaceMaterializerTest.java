package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class McpWorkspaceMaterializerTest {
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();
    private final Map<UUID, String> secrets = Map.of(first, "first-secret", second, "second-secret");
    private final McpWorkspaceMaterializer materializer = new McpWorkspaceMaterializer(json, id -> Optional.ofNullable(secrets.get(id)));
    @TempDir Path root;

    private McpRunSnapshot.Setting local(UUID id) throws Exception {
        return new McpRunSnapshot.Setting(McpTransport.STDIO, json.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"echo","args":["a b",""]},
                 "environment":[{"name":"TOKEN","value":{"kind":"SECRET","secret_id":"%s"}}]}
                """.formatted(id)), List.of("TOKEN"));
    }

    private McpRunSnapshot.Setting remote(String id) throws Exception {
        return new McpRunSnapshot.Setting(McpTransport.HTTP, json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":"SECRET","secret_id":"%s"}}},
                 "headers":[{"name":"X-Label","value":{"kind":"PLAIN","value":"literal"}},
                            {"name":"X-Api-Key","value":{"kind":"SECRET","secret_id":"%s"}}]}
                """.formatted(id, first)), List.of());
    }

    private RunEntity run(Map<String, McpRunSnapshot.Setting> settings, List<String> refs) throws Exception {
        var snapshot = new McpRunSnapshot(1, Instant.now(), settings, Map.of(
                "build", new McpRunSnapshot.NodeBinding(refs, refs, List.of()),
                "verify", new McpRunSnapshot.NodeBinding(List.of(), List.of(), List.of())), List.of());
        return RunEntity.builder().mcpSnapshotJson(json.writeValueAsString(snapshot)).build();
    }

    private List<AcpMcpServer> prepare(String agent, RunEntity run, String node) {
        return materializer.materialize(run, FlowModel.builder().codingAgent(agent).build(),
                NodeModel.builder().id(node).type("ai").build(), root.resolve("main"), root);
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode", "claude", "codex"})
    void preparesOnlyResolvedServersAndIsolatesSameNamedVariables(String agent) throws Exception {
        var run = run(Map.of("a", local(first), "b", local(second), "unused", local(UUID.randomUUID()),
                "http", remote(second.toString())), List.of("b", "http", "a"));
        var servers = prepare(agent, run, "build");
        assertEquals(List.of("b", "http", "a"), servers.stream().map(AcpMcpServer::name).toList());
        var b = assertInstanceOf(AcpMcpServer.Stdio.class, servers.getFirst());
        assertTrue(Path.of(b.command()).isAbsolute());
        assertEquals(List.of("a b", ""), b.args());
        assertEquals(List.of(new AcpMcpServer.Entry("TOKEN", "second-secret")), b.env());
        assertEquals("first-secret", ((AcpMcpServer.Stdio) servers.getLast()).env().getFirst().value());
        var http = assertInstanceOf(AcpMcpServer.Http.class, servers.get(1));
        assertEquals("https://demo.test/mcp", http.url());
        assertEquals(List.of("Bearer second-secret", "literal", "first-secret"),
                http.headers().stream().map(AcpMcpServer.Entry::value).toList());
        assertFalse(servers.toString().contains("-secret"));
        assertFalse(run.getMcpSnapshotJson().contains("-secret"));
        assertTrue(prepare(agent, run, "verify").isEmpty());
        assertTrue(prepare(agent, RunEntity.builder().build(), "build").isEmpty());
        assertFalse(Files.exists(root.resolve(".hgsdlc/mcp/claude-mcp.json")));
        assertFalse(Files.exists(root.resolve("." + agent + "/settings.json")));
        if (agent.equals("codex")) {
            assertEquals("[features]\nmulti_agent = true\n", Files.readString(root.resolve(".codex-home/config.toml")));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void removesStaleWorkspaceServersWhilePreservingProviderAndPermissions(String agent) throws Exception {
        var settings = Files.createDirectories(root.resolve("." + agent)).resolve("settings.json");
        Files.writeString(settings, """
                {"model":"configured","permissions":{"defaultMode":"acceptEdits"},
                 "mcpServers":{"old":{"command":"obsolete"}},"mcp":{"allowed":["old"]}}
                """);
        prepare(agent, run(Map.of("a", local(first)), List.of("a")), "build");
        assertEquals(json.readTree("""
                {"model":"configured","permissions":{"defaultMode":"acceptEdits"}}
                """), json.readTree(settings.toFile()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"environment", "headers", "authorization"})
    void rejectsLegacySnapshotEntriesThatCollideAfterNormalization(String field) throws Exception {
        var setting = field.equals("environment") ? local(first) : remote(second.toString());
        switch (field) {
            case "headers" -> setting.config().withObject("/headers/0").put("name", " x-api-key ");
            case "authorization" -> setting.config().withObject("/headers/0").put("name", " AUTHORIZATION ");
            default -> {
                setting.config().withObject("/environment/0").put("name", " PATH ");
                setting.config().withArray(JsonPointer.compile("/environment")).addObject().put("name", "PATH")
                        .putObject("value").put("kind", "PLAIN").put("value", "missing");
            }
        }
        var run = run(Map.of("docs", setting), List.of("docs"));
        var error = assertThrows(ValidationException.class, () -> prepare("qwen", run, "build"));
        assertTrue(error.getMessage().contains("Conflicting"));
    }

    @Test
    void normalizesLegacyBearerAndEntryNamesInRunSnapshots() throws Exception {
        var remote = remote(first.toString());
        remote.config().withObject("/connection/auth").put("type", " bearer ");
        remote.config().withObject("/headers/0").put("name", " X-Label ");
        var local = local(first);
        local.config().withObject("/environment/0").put("name", " TOKEN ");
        var run = run(Map.of("docs", remote, "tools", local), List.of("docs", "tools"));
        var servers = prepare("qwen", run, "build");
        var headers = assertInstanceOf(AcpMcpServer.Http.class, servers.getFirst()).headers();
        assertEquals(new AcpMcpServer.Entry("Authorization", "Bearer first-secret"), headers.getFirst());
        assertEquals("X-Label", headers.get(1).name());
        assertEquals("TOKEN", assertInstanceOf(AcpMcpServer.Stdio.class, servers.getLast()).env().getFirst().name());
    }

    @Test
    void acceptsLegacyHttpUrlOnlyWhenItMatchesTheEndpoint() throws Exception {
        var setting = remote(first.toString());
        var connection = setting.config().withObject("/connection");
        connection.put("httpUrl", connection.path("url").asText());
        var valid = run(Map.of("docs", setting), List.of("docs"));
        var server = assertInstanceOf(AcpMcpServer.Http.class, prepare("claude", valid, "build").getFirst());
        assertEquals("https://demo.test/mcp", server.url());

        connection.put("httpUrl", "https://other.test/mcp");
        var invalid = run(Map.of("docs", setting), List.of("docs"));
        var failure = assertThrows(ValidationException.class, () -> prepare("claude", invalid, "build"));
        assertTrue(failure.getMessage().contains("connection.httpUrl"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"absolute", "relative", "empty"})
    void resolvesBareCommandUsingServerPathAndChildWorkingDirectory(String entry) throws Exception {
        Path cwd = Files.createDirectories(root.resolve("main/tools"));
        Path bin = entry.equals("empty") ? cwd : Files.createDirectories(cwd.resolve("our bin"));
        Path executable = Files.writeString(bin.resolve("echo"), "#!/bin/sh\npwd\n");
        assertTrue(executable.toFile().setExecutable(true));
        String path = "missing" + java.io.File.pathSeparator
                + (entry.equals("absolute") ? bin.toString() : cwd.relativize(bin).toString());
        var setting = local(first);
        setting.config().withObject("/connection").put("cwd", "${PROJECT_ROOT}/tools");
        var environment = setting.config().withObject("/environment/0");
        environment.put("name", "PATH").putObject("value").put("kind", "PLAIN").put("value", path);
        var run = run(Map.of("demo", setting), List.of("demo"));
        var server = assertInstanceOf(AcpMcpServer.Stdio.class, prepare("qwen", run, "build").getFirst());
        assertTrue(Path.of(server.command()).isAbsolute());
        assertTrue(server.args().contains(executable.toString()));
        assertEquals(path, server.env().getFirst().value());
    }

    @Test
    void explicitServerPathNeverFallsBackToWorkerPathOrExposesInvalidInput() throws Exception {
        var setting = local(first);
        var environment = setting.config().withObject("/environment/0");
        environment.put("name", " PATH ").putObject("value").put("kind", "PLAIN").put("value", "missing");
        var missing = run(Map.of("demo", setting), List.of("demo"));
        var failure = assertThrows(ValidationException.class, () -> prepare("qwen", missing, "build"));
        assertTrue(failure.getMessage().contains("Executable not found"));

        environment.withObject("/value").put("value", "private-path\0invalid");
        var invalid = run(Map.of("demo", setting), List.of("demo"));
        var rejected = assertThrows(ValidationException.class, () -> prepare("qwen", invalid, "build"));
        assertFalse(rejected.getMessage().contains("private-path"));
        assertNull(rejected.getCause());
    }

    @Test
    void stdioWorkingDirectoryAppliesOnlyToTheChildAndArgsRemainLiteral() throws Exception {
        var dir = Files.createDirectories(root.resolve("main/tools with spaces"));
        var setting = new McpRunSnapshot.Setting(McpTransport.STDIO, json.readTree("""
                {"connection":{"command":"pwd","cwd":"${PROJECT_ROOT}/tools with spaces","type":"LOCAL_COMMAND"}}
                """), List.of());
        var server = (AcpMcpServer.Stdio) prepare("codex", run(Map.of("pwd", setting), List.of("pwd")), "build").getFirst();
        var command = new java.util.ArrayList<>(List.of(server.command()));
        command.addAll(server.args());
        var process = new ProcessBuilder(command).directory(root.toFile()).start();
        assertEquals(0, process.waitFor());
        assertEquals(dir.toRealPath().toString(), process.inputReader().readLine());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-a-uuid", "00000000-0000-0000-0000-000000000099"})
    void unavailableSecretFailsBeforeWritingSettings(String id) throws Exception {
        var run = run(Map.of("docs", remote(id)), List.of("docs"));
        var failure = assertThrows(ValidationException.class, () -> prepare("codex", run, "build"));
        assertTrue(failure.getMessage().contains("docs"));
        assertTrue(failure.getMessage().contains("auth:bearer"));
        assertFalse(Files.exists(root.resolve(".codex-home/config.toml")));
    }

    @Test
    void failsForMissingSettingsAndUnrepresentableOptions() throws Exception {
        var missing = run(Map.of(), List.of("absent"));
        assertThrows(ValidationException.class, () -> prepare("claude", missing, "build"));
        var setting = local(first);
        ((com.fasterxml.jackson.databind.node.ObjectNode) setting.config().get("connection")).put("timeout", 10);
        var unsupported = run(Map.of("demo", setting), List.of("demo"));
        var failure = assertThrows(ValidationException.class, () -> prepare("qwen", unsupported, "build"));
        assertTrue(failure.getMessage().contains("connection.timeout"));
    }
}
