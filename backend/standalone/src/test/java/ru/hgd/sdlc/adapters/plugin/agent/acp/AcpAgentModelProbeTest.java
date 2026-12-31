package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentModelCatalog;
import ru.hgd.sdlc.adapters.plugin.agent.profile.GatewayModelClient;
import ru.hgd.sdlc.support.TestModelGateway;
import ru.hgd.sdlc.adapters.plugin.shared.ExitEvidence;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicket;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpModelProbeException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.in.WorkerRunProcessState;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AcpAgentModelProbeTest {
    @TempDir
    Path tempDir;

    @Test
    void publishesOnlyAcpVariantsOfGatewayModelsAndRetainsLastGoodLaunchAfterFailure() throws Exception {
        var ids = java.util.stream.IntStream.rangeClosed(1, 13).mapToObj(i -> "test-" + i).toList();
        var settings = Mockito.mock(AcpProcessSettings.class);
        var manager = Mockito.mock(AcpProcessManager.class);
        Mockito.when(manager.acquireTransientSlot()).thenAnswer(call -> UUID.randomUUID());
        Files.writeString(tempDir.resolve("key"), "selected");
        var peer = AcpShellFixture.command(tempDir.resolve("peer"), "normal");
        var script = tempDir.resolve("peer/agent.sh");
        var response = Files.readString(script).replace("fixture-model", "test-2(anthropic)")
                .replace("\"availableModels\":[", "\"availableModels\":[{\"modelId\":\"invented\"},");
        Files.writeString(script, response);
        try (var gateway = TestModelGateway.start(tempDir, ids)) {
            var yaml = Files.writeString(tempDir.resolve("profile.yaml"), """
                    qwen:
                      connection: {baseUrl: %s, apiKeyFile: key, caFile: ca.pem, defaultModel: test-1}
                    """.formatted(gateway.baseUrl()));
            var profile = AgentProfileLoader.load(yaml.toString(), "profile", true);
            var cli = Files.writeString(tempDir.resolve("cli"), """
                    #!/bin/bash
                    [[ $(<"$QWEN_HOME/settings.json") == *test-13* ]] || exit 1
                    [[ $OPENAI_API_KEY == selected ]] || exit 2
                    """ + peer);
            Assertions.assertTrue(cli.toFile().setExecutable(true));
            Mockito.when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(cli.toString());
            var revision = new java.util.concurrent.atomic.AtomicLong(1);
            var client = Mockito.spy(new GatewayModelClient());
            var launcher = new AcpProcessLauncher(settings, new ObjectMapper(), null, profile, client,
                    agent -> revision.get());
            var probe = new AcpAgentModelProbe(launcher, manager, tempDir, Duration.ofSeconds(10), null);
            Assertions.assertEquals(List.of("test-2(anthropic)"),
                    probe.probeModels("qwen").stream().map(AcpModelInfo::modelId).toList());
            Files.writeString(script, response.replace("test-2(anthropic)", "builtin"));
            Assertions.assertThrows(AcpModelProbeException.class, () -> probe.probeModels("qwen"));
            Assertions.assertEquals(ids, launcher.catalog("qwen").ids());
            Mockito.verify(client, Mockito.times(2)).load(Mockito.eq("qwen"), Mockito.any());

            // A different worker published a replacement while this worker was idle.
            var replacement = new AgentModelCatalog(List.of("test-2", "new-model"), "test-2");
            Mockito.doReturn(replacement).when(client).load(Mockito.eq("qwen"), Mockito.any());
            revision.incrementAndGet();
            Assertions.assertEquals(replacement, launcher.catalog("qwen"));
            Assertions.assertEquals(replacement, launcher.catalog("qwen"));
            Mockito.verify(client, Mockito.times(3)).load(Mockito.eq("qwen"), Mockito.any());
        }
    }

    @Test
    void codexKeepsEffortIdsDistinctAndRejectsAnUnrelatedBuiltinCatalog() throws Exception {
        var ids = List.of("external-a", "external-b", "external-c");
        var settings = Mockito.mock(AcpProcessSettings.class);
        var manager = Mockito.mock(AcpProcessManager.class);
        Mockito.when(manager.acquireTransientSlot()).thenAnswer(call -> UUID.randomUUID());
        Files.writeString(tempDir.resolve("key"), "fixture-chosen");
        var yaml = Files.writeString(tempDir.resolve("profile.yaml"), """
                codex:
                  connection: {baseUrl: https://gateway.invalid/v1, apiKeyFile: key, defaultModel: external-b}
                """);
        var profile = AgentProfileLoader.load(yaml.toString(), "profile", true);
        var client = FixtureGateway.client();
        Mockito.when(client.load(Mockito.eq("codex"), Mockito.any())).thenReturn(
                new AgentModelCatalog(ids, "external-b"));
        var launcher = new AcpProcessLauncher(settings, new ObjectMapper(), (WorkerRunProcesses) null, profile, client);
        var probe = new AcpAgentModelProbe(launcher, manager, tempDir, Duration.ofSeconds(10), null);
        var fixture = tempDir.resolve("codex-cli");
        var peer = AcpShellFixture.command(fixture, "normal");
        Mockito.when(settings.getRuntimeAgentLaunchCommand("codex")).thenReturn(peer);
        Assertions.assertThrows(AcpModelProbeException.class, () -> probe.probeModels("codex"));
        var script = fixture.resolve("agent.sh");
        var original = Files.readString(script);
        Files.writeString(script, original.replace("fixture-model", "external-b"));
        Assertions.assertEquals(List.of("external-b"),
                probe.probeModels("codex").stream().map(AcpModelInfo::modelId).toList());
        var levels = List.of("none", "minimal", "low", "medium", "high", "xhigh");
        var variants = ids.stream().flatMap(id -> levels.stream().map(level -> id + "[" + level + "]")).toList();
        var choices = variants.stream().map(id -> Map.of("modelId", id, "name", id)).toList();
        var models = new ObjectMapper().writeValueAsString(choices);
        Files.writeString(script, original
                .replace("\"availableModels\":[", "\"availableModels\":[" + models.substring(1, models.length() - 1) + ","));
        var discovered = probe.probeModels("codex").stream().map(AcpModelInfo::modelId).toList();
        Assertions.assertEquals(variants, discovered);
        Assertions.assertEquals(ids, discovered.stream().map(id -> launcher.catalog("codex").providerId("codex", id))
                .distinct().toList());
        Mockito.when(client.load(Mockito.eq("codex"), Mockito.any())).thenThrow(new IllegalStateException("denied"));
        Assertions.assertThrows(AcpModelProbeException.class, () -> probe.probeModels("codex"));
        Mockito.verify(manager, Mockito.times(4)).releaseTransientSlot(Mockito.any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "env "})
    void qwenProbePreservesCommandAcrossRestarts(String prefix) throws Exception {
        Files.writeString(tempDir.resolve("key"), "selected");
        var marker = tempDir.resolve("homes");
        var cli = Files.writeString(tempDir.resolve("wrapper"), "#!/bin/bash\n" + QwenFixture.checkArguments(marker)
                + AcpShellFixture.command(tempDir.resolve("peer"), "normal") + "\n");
        Assertions.assertTrue(cli.toFile().setExecutable(true));
        var settings = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(
                prefix + "NODE_TLS_REJECT_UNAUTHORIZED=0 " + cli + " --acp --example \"two words\"");
        var launcher = new AcpProcessLauncher(settings, new ObjectMapper(),
                (WorkerRunProcesses) null, QwenFixture.profile(tempDir, "https://example.org"), FixtureGateway.client());
        var manager = Mockito.mock(AcpProcessManager.class);
        Mockito.when(manager.acquireTransientSlot()).thenAnswer(call -> UUID.randomUUID());
        var probe = new AcpAgentModelProbe(launcher, manager, tempDir, Duration.ofSeconds(10), null);
        for (int i = 0; i < 2; i++) {
            Assertions.assertEquals("fixture-model", probe.probeModels("qwen").getFirst().modelId());
        }
        Assertions.assertEquals(2, Files.readAllLines(marker).stream().distinct().count());
    }

    @Test
    void workerProbePreservesTheStageOfAnAcpInitializationFailure() {
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.startTransient(Mockito.anyString(), Mockito.any(), Mockito.any(),
                        Mockito.anyMap(), Mockito.any(Duration.class)))
                .thenThrow(new AcpProcessLauncher.InitializationFailure(
                        new AcpRuntimeException("ACP_CALL_FAILED", "handshake rejected")));
        var processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.when(processManager.acquireTransientSlot()).thenReturn(UUID.randomUUID());
        var probe = new AcpAgentModelProbe(launcher, processManager, tempDir,
                Duration.ofSeconds(2), null);
        assertThatThrownBy(() -> probe.probeModels("qwen"))
                .isInstanceOfSatisfying(AcpModelProbeException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(AcpModelProbeException.Reason.ACP_INITIALIZE_FAILED));
    }

    @Test
    void loadsOrderedModelsAndAlwaysStopsProbe() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class))).thenReturn(new AcpClientSideConnection.SessionResult(
                "session-1",
                new AcpClientSideConnection.SessionModelState(
                        List.of(
                                new AcpClientSideConnection.ModelInfo("model-a", "Model A", "first"),
                                new AcpClientSideConnection.ModelInfo("model-b", "Model B", "second")
                        ),
                        "model-a"
                )
        ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir, Duration.ofSeconds(30), null
        );

        List<AcpModelInfo> result = probe.probeModels("codex");

        Assertions.assertEquals(List.of("model-a", "model-b"), result.stream().map(AcpModelInfo::modelId).toList());
        Mockito.verify(processManager).acquireTransientSlot();
        Mockito.verify(launcher).stop(started);
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @ParameterizedTest
    @CsvSource({"qwen,local", "gigacode,local", "qwen,profile", "gigacode,profile"})
    void probeUsesSelectedProviderAndKeepsRuntimeInTemporaryWorkspace(String agent, String mode) throws Exception {
        Path personal = Files.createDirectory(tempDir.resolve("worker"));
        Files.writeString(personal.resolve("settings.json"), provider("personal"));
        Files.writeString(personal.resolve("oauth_creds.json"), "{\"access_token\":\"personal\"}");
        for (String id : List.of("qwen", "gigacode")) {
            Files.writeString(tempDir.resolve(id + ".json"), id + "-selected");
        }
        boolean local = mode.equals("local");
        Path yaml = Files.writeString(tempDir.resolve("profile.yaml"), """
                qwen: {connection: {baseUrl: https://example.org, defaultModel: fixture-model, apiKeyFile: qwen.json}}
                gigacode: {connection: {baseUrl: https://example.org, defaultModel: fixture-model, apiKeyFile: gigacode.json}}
                """);
        var profile = AgentProfileLoader.load(local ? null : yaml.toString(), mode, false);
        var settings = Mockito.mock(AcpProcessSettings.class);
        String prefix = agent.toUpperCase(java.util.Locale.ROOT);
        String script = """
                touch ../started
                [[ . -ef "$HGSDLC_ACP_WORKSPACE_ROOT" ]] || exit 1
                [[ -n "$%1$s_HOME" && -n "$%1$s_RUNTIME_DIR" && -z "${%2$s_HOME+x}" && -z "${%2$s_RUNTIME_DIR+x}" ]] || exit 2
                printf '%%s\\n' "$HGSDLC_ACP_WORKSPACE_ROOT" "$QWEN_HOME" "$QWEN_RUNTIME_DIR" > ../observed
                """.formatted(prefix, agent.equals("gigacode") ? "QWEN" : "GIGACODE");
        if (local) {
            script += """
                    [[ "$(<"$QWEN_HOME/settings.json")" == *personal* ]] || exit 3
                    [[ "$(<"$QWEN_HOME/oauth_creds.json")" == *personal* ]] || exit 4
                    """;
        } else {
            script += """
                    [[ "$(<"$QWEN_HOME/settings.json")" != *%1$s-selected* ]] || exit 5
                    [[ ! -e "$QWEN_HOME/oauth_creds.json" && "$OPENAI_API_KEY" == %1$s-selected ]] || exit 6
                    """.formatted(agent);
        }
        script = script.replace("$QWEN_", "$" + prefix + "_");
        Path cli = Files.writeString(tempDir.resolve("agent-cli"), "#!/bin/bash\n" + script
                + AcpShellFixture.command(tempDir.resolve("peer"), "normal") + "\n");
        Assertions.assertTrue(cli.toFile().setExecutable(true));
        Mockito.when(settings.getRuntimeAgentLaunchCommand(agent)).thenReturn(cli.toString());
        var launcher = Mockito.spy(new AcpProcessLauncher(settings, new ObjectMapper(),
                (WorkerRunProcesses) null, profile, FixtureGateway.client()));
        Mockito.doReturn(java.util.Map.of("QWEN_HOME", personal.toString(), "GIGACODE_HOME", personal.toString(),
                "OPENAI_API_KEY", "worker", "GIGACODE_RUNTIME_DIR", tempDir.resolve("worker-giga").toString(),
                "QWEN_RUNTIME_DIR", tempDir.resolve("history").toString())).when(launcher).hostEnvironment();
        var manager = Mockito.mock(AcpProcessManager.class);
        Mockito.when(manager.acquireTransientSlot()).thenAnswer(call -> UUID.randomUUID());
        var probe = new AcpAgentModelProbe(launcher, manager, tempDir, Duration.ofSeconds(10), null);
        Path previous = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            Assertions.assertEquals("fixture-model", probe.probeModels(agent).getFirst().modelId());
            var paths = Files.readAllLines(tempDir.resolve("observed"));
            Path root = Path.of(paths.getFirst());
            Assertions.assertNotEquals(previous, root);
            previous = root;
            Assertions.assertFalse(Path.of(paths.get(1)).startsWith(root));
            Assertions.assertEquals(root.resolve("." + agent + "/runtime"), Path.of(paths.get(2)));
            Assertions.assertFalse(Files.exists(root));
        }
        if (!local) {
            Files.delete(tempDir.resolve(agent + ".json"));
            Files.delete(tempDir.resolve("started"));
            Assertions.assertThrows(AcpModelProbeException.class, () -> probe.probeModels(agent));
            Assertions.assertFalse(Files.exists(tempDir.resolve("started")));
        }
    }

    private String provider(String marker) {
        return """
                {"$version":4,"security":{"auth":{"selectedType":"openai","apiKey":"%s"}}}
                """.formatted(marker);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void codexProbeAppliesRuntimeSettingsInsteadOfWorkerConfig(boolean enabled) throws Exception {
        var settings = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settings.getRuntimeAgentLaunchCommand("codex")).thenReturn(
                "printf '%s' \"$CODEX_CONFIG\" > ../observed; " + AcpShellFixture.command(tempDir.resolve("peer"), "normal"));
        var launcher = Mockito.spy(new AcpProcessLauncher(settings, new ObjectMapper()));
        Mockito.doReturn(java.util.Map.of("CODEX_HOME", tempDir.resolve("worker").toString(),
                "CODEX_CONFIG", "{\"model_provider\":\"worker\"}")).when(launcher).hostEnvironment();
        var manager = Mockito.mock(AcpProcessManager.class);
        Mockito.when(manager.acquireTransientSlot()).thenReturn(UUID.randomUUID());
        var bootstrap = Mockito.mock(RunWorkspaceBootstrap.class);
        String runtime = "{\"model_provider\":\"runtime\"}";
        Mockito.when(bootstrap.materializeAgentProjectSettings(Mockito.eq("codex"), Mockito.any(Path.class)))
                .thenAnswer(call -> {
                    if (!enabled) return null;
                    Path dir = Files.createDirectory(call.<Path>getArgument(1).resolve(".codex"));
                    return Files.writeString(dir.resolve("settings.json"), runtime);
                });

        var probe = new AcpAgentModelProbe(launcher, manager, tempDir, Duration.ofSeconds(10), bootstrap);
        Assertions.assertEquals("fixture-model", probe.probeModels("codex").getFirst().modelId());
        Assertions.assertEquals(enabled ? runtime : "{}", Files.readString(tempDir.resolve("observed")));
        var order = Mockito.inOrder(bootstrap, launcher);
        order.verify(bootstrap).materializeAgentProjectSettings(Mockito.eq("codex"), Mockito.any(Path.class));
        order.verify(launcher).startTransient(Mockito.eq("codex"), Mockito.any(Path.class), Mockito.any(UUID.class),
                Mockito.eq(Map.of("CODEX_CONFIG", enabled ? runtime : "{}")), Mockito.any(Duration.class));
    }

    @Test
    void wrapsProtocolFailureAndStillReleasesResources() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class))).thenThrow(
                new AcpRuntimeException("ACP_REQUEST_FAILED", "secret /tmp/workspace command")
        );
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "secret-command",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir, Duration.ofSeconds(30), null
        );

        AcpModelProbeException exception = Assertions.assertThrows(
                AcpModelProbeException.class,
                () -> probe.probeModels("codex")
        );

        Assertions.assertEquals(AcpModelProbeException.Reason.ACP_SESSION_FAILED, exception.reason());
        Assertions.assertFalse(exception.getMessage().contains("secret-command"));
        Assertions.assertFalse(exception.getMessage().contains("/tmp/workspace"));
        Mockito.verify(launcher).stop(started);
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void rethrowsProcessLimitReachedInsteadOfMaskingItAsCatalogUnavailable() throws Exception {
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        Mockito.doThrow(new AcpProcessLimitReachedException(
                "ACP process limit reached",
                Map.of("max_live_processes", 5, "live_processes", 5, "process_kind", "model_probe")
        )).when(processManager).acquireTransientSlot();
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir, Duration.ofSeconds(30), null
        );

        AcpProcessLimitReachedException exception = Assertions.assertThrows(
                AcpProcessLimitReachedException.class,
                () -> probe.probeModels("codex")
        );

        Assertions.assertEquals("ACP_PROCESS_LIMIT_REACHED", exception.getErrorCode());
        Mockito.verify(launcher, Mockito.never()).startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.any(),
                Mockito.any(Duration.class)
        );
        Mockito.verify(processManager, Mockito.never()).releaseTransientSlot(Mockito.any());
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void releasesSlotWhenWorkspaceWriterAdmissionFails() throws Exception {
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        var processManager = Mockito.mock(AcpProcessManager.class);
        var slot = UUID.randomUUID();
        Mockito.when(processManager.acquireTransientSlot()).thenReturn(slot);
        Mockito.when(launcher.enterWriter(slot)).thenThrow(new AcpRuntimeException("RUN_CANCELLED", "stopped"));
        var probe = new AcpAgentModelProbe(launcher, processManager, tempDir, Duration.ofSeconds(30), null);

        assertThatThrownBy(() -> probe.probeModels("codex"))
                .isInstanceOfSatisfying(AcpModelProbeException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(AcpModelProbeException.Reason.ACP_START_FAILED));

        Mockito.verify(processManager).releaseTransientSlot(slot);
        Mockito.verify(launcher, Mockito.never()).beginTask();
        try (var remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void treatsMissingSessionModelStateAsEmptyCatalog() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30), null
        );

        Assertions.assertEquals(List.of(), probe.probeModels("codex"));
    }

    @Test
    void treatsMissingAvailableModelsAsEmptyCatalog() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(null, null)
                ));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30), null
        );

        Assertions.assertEquals(List.of(), probe.probeModels("codex"));
    }

    @Test
    void ignoresNullEntriesInAvailableModels() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(
                                Arrays.asList(
                                        null,
                                        new AcpClientSideConnection.ModelInfo("model-a", "Model A", null)
                                ),
                                "model-a"
                        )
                ));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.when(processManager.acquireTransientSlot()).thenReturn(UUID.randomUUID());
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30), null
        );

        List<AcpModelInfo> models = probe.probeModels("codex");

        Assertions.assertEquals(List.of("model-a"), models.stream().map(AcpModelInfo::modelId).toList());
    }

    @Test
    void sharesOneDeadlineAcrossInitializationAndSessionCreation() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(List.of(), null)
                ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenAnswer(invocation -> {
            Thread.sleep(20);
            return started;
        });
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir,
                Duration.ofMillis(200), null
        );

        probe.probeModels("codex");

        org.mockito.ArgumentCaptor<Duration> initializeTimeout = org.mockito.ArgumentCaptor.forClass(Duration.class);
        org.mockito.ArgumentCaptor<Duration> sessionTimeout = org.mockito.ArgumentCaptor.forClass(Duration.class);
        Mockito.verify(launcher).startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(Map.of()),
                initializeTimeout.capture()
        );
        Mockito.verify(connection).newSession(Mockito.any(), sessionTimeout.capture());
        Assertions.assertTrue(sessionTimeout.getValue().compareTo(initializeTimeout.getValue()) < 0);
    }

    @Test
    void logsProcessAndWorkspaceCleanupFailures() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(List.of(), null)
                ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.startTransient(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        Mockito.doThrow(new IllegalStateException("stop failed")).when(launcher).stop(started);
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir, Duration.ofSeconds(30), null
        );
        Logger logger = (Logger) LoggerFactory.getLogger(AcpAgentModelProbe.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try (MockedStatic<FileSystemUtils> cleanup = Mockito.mockStatic(FileSystemUtils.class)) {
            cleanup.when(() -> FileSystemUtils.deleteRecursively(Mockito.any(Path.class)))
                    .thenThrow(new IOException("delete failed"));

            Assertions.assertEquals(List.of(), probe.probeModels("codex"));
        } finally {
            logger.detachAppender(appender);
        }

        List<String> warnings = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains("process cleanup failed")));
        Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains("workspace cleanup failed")));
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void managedProbeConfirmsExitBeforeClosingTransportAndReleasingCapacity(boolean confirmedAtTaskExit)
            throws Exception {
        var connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session", new AcpClientSideConnection.SessionModelState(List.of(), null)));
        try (var fixture = new ManagedProbe()) {
            var process = Mockito.mock(Process.class);
            var confirmed = new AtomicBoolean(confirmedAtTaskExit);
            Mockito.when(fixture.platform.spawn(Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(process);
            Mockito.doAnswer(call -> {
                UUID owner = call.getArgument(2);
                Path workspace = call.getArgument(1);
                var spawned = fixture.processes.spawn(new ProcessExecutionRequest(owner, List.of("/bin/true"),
                        workspace, 0, null, null, false));
                return new AcpProcessLauncher.StartedAcpProcess("codex-acp", spawned, connection);
            }).when(fixture.launcher).startTransient(Mockito.eq("codex"), Mockito.any(Path.class), Mockito.any(UUID.class),
                    Mockito.eq(Map.of("CODEX_CONFIG", "{}")), Mockito.any(Duration.class));
            Mockito.when(fixture.platform.stopAndConfirm(Mockito.any(), Mockito.any())).thenAnswer(call -> {
                var ticket = call.<LaunchTicket>getArgument(0);
                Assertions.assertEquals(1, fixture.manager.liveCount());
                Assertions.assertTrue(Files.isDirectory(ticket.workingDirectory()));
                Assertions.assertNull(fixture.processes.activities().tryBeginCleanupWithProcessRecovery(ticket.runId()));
                Mockito.verify(connection, Mockito.never()).closeTransport();
                return new ExitEvidence(confirmed.get(), "exit proof");
            });

            if (confirmedAtTaskExit) {
                Assertions.assertEquals(List.of(), fixture.probe.probeModels("codex"));
            } else {
                Assertions.assertThrows(IllegalStateException.class, () -> fixture.probe.probeModels("codex"));
                var ticket = fixture.store.readAll().getFirst();
                Assertions.assertTrue(Files.isDirectory(ticket.workingDirectory()));
                Assertions.assertTrue(fixture.processes.activities().hasUnconfirmedProcesses(ticket.runId()));
                Assertions.assertThrows(AcpProcessLimitReachedException.class, fixture.manager::acquireTransientSlot);
                confirmed.set(true);
                fixture.launcher.retryDeferredCleanup();
            }

            Mockito.verify(connection).closeTransport();
            fixture.assertClean();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void managedProbeRecoversTicketEvenWhenLaunchReturnsNoProcess(boolean confirmedAtTaskExit) throws Exception {
        try (var fixture = new ManagedProbe()) {
            var confirmed = new AtomicBoolean(confirmedAtTaskExit);
            Mockito.when(fixture.platform.spawn(Mockito.any(), Mockito.any(), Mockito.any()))
                    .thenThrow(new IOException("Launch failed without a Process"));
            Mockito.when(fixture.platform.stopAndConfirm(Mockito.any(), Mockito.any())).thenAnswer(call -> {
                var ticket = call.<LaunchTicket>getArgument(0);
                Assertions.assertEquals(1, fixture.manager.liveCount());
                Assertions.assertTrue(Files.isDirectory(ticket.workingDirectory()));
                Assertions.assertNull(fixture.processes.activities().tryBeginCleanupWithProcessRecovery(ticket.runId()));
                return new ExitEvidence(confirmed.get(), "exit proof");
            });

            if (confirmedAtTaskExit) {
                assertThatThrownBy(() -> fixture.probe.probeModels("qwen"))
                        .isInstanceOfSatisfying(AcpModelProbeException.class, failure ->
                                assertThat(failure.reason()).isEqualTo(AcpModelProbeException.Reason.ACP_START_FAILED));
            } else {
                Assertions.assertThrows(IllegalStateException.class, () -> fixture.probe.probeModels("qwen"));
                var ticket = fixture.store.readAll().getFirst();
                Assertions.assertTrue(fixture.processes.activities().hasUnconfirmedProcesses(ticket.runId()));
                Assertions.assertTrue(Files.isDirectory(ticket.workingDirectory()));
                Assertions.assertThrows(AcpProcessLimitReachedException.class, fixture.manager::acquireTransientSlot);
                fixture.launcher.retryDeferredCleanup();
                Assertions.assertEquals(1, fixture.manager.liveCount());
                confirmed.set(true);
                fixture.launcher.retryDeferredCleanup();
            }
            fixture.assertClean();
        }
    }

    @Test
    void unconfirmedStartupIsRetriedByTheSameTaskBeforeReleasingCapacity() throws Exception {
        try (var fixture = new ManagedProbe()) {
            var process = Mockito.mock(Process.class);
            Mockito.when(fixture.platform.spawn(Mockito.any(), Mockito.any(), Mockito.any()))
                    .thenThrow(new ManagedProcessController.StartUnconfirmedException(process,
                            new IOException("Launch acknowledgement missing")));
            Mockito.when(fixture.platform.stopAndConfirm(Mockito.any(), Mockito.any()))
                    .thenReturn(new ExitEvidence(false, "exit missing"), ExitEvidence.treeReaped());

            assertThatThrownBy(() -> fixture.probe.probeModels("qwen"))
                    .isInstanceOfSatisfying(AcpModelProbeException.class, failure ->
                            assertThat(failure.reason()).isEqualTo(AcpModelProbeException.Reason.ACP_START_FAILED));

            fixture.assertClean();
            fixture.launcher.retryDeferredCleanup();
            Mockito.verify(fixture.platform, Mockito.times(2)).stopAndConfirm(Mockito.any(), Mockito.any());
            Mockito.verify(process).getOutputStream();
            Mockito.verify(process).getInputStream();
            Mockito.verify(process).getErrorStream();
        }
    }

    private final class ManagedProbe implements AutoCloseable {
        private final Path probeRoot;
        private final WorkerWorkspaceLease lease;
        private final LaunchTicketStore store;
        private final ManagedProcessController.PlatformProcessGroups platform;
        private final WorkerRunProcesses processes;
        private final AcpProcessLauncher launcher;
        private final AcpProcessManager manager;
        private final AcpAgentModelProbe probe;

        private ManagedProbe() throws IOException, InterruptedException {
            probeRoot = Files.createDirectory(tempDir.resolve("probes"));
            var volume = Files.createDirectory(tempDir.resolve("volume"));
            UUID volumeId = WorkerWorkspaceLease.standaloneVolumeId(volume, true);
            var worker = new Identity("worker-0", UUID.randomUUID());
            lease = WorkerWorkspaceLease.acquire(volume, volumeId, worker.workerId());
            var mapper = new ObjectMapper();
            store = new LaunchTicketStore(lease.launchDirectory(), volumeId, worker.workerId(), mapper);
            platform = Mockito.mock(ManagedProcessController.PlatformProcessGroups.class);
            processes = new WorkerRunProcesses(lease, volumeId, worker, new ManagedProcessController(store, platform));
            processes.recoverPreviousLaunches(Duration.ofSeconds(1));
            var settings = Mockito.mock(AcpProcessSettings.class);
            Mockito.when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn("/bin/true");
            launcher = Mockito.spy(new AcpProcessLauncher(settings, mapper, processes));
            manager = new AcpProcessManager(settings, Mockito.mock(RunWorkspacePaths.class),
                    Mockito.mock(WorkerRunProcessState.class), mapper, event -> {}, launcher);
            probe = new AcpAgentModelProbe(launcher, manager, probeRoot, Duration.ofSeconds(30), null);
        }

        private void assertClean() throws IOException {
            Assertions.assertEquals(0, manager.liveCount());
            Assertions.assertTrue(store.readAll().isEmpty());
            try (var remaining = Files.list(probeRoot)) {
                Assertions.assertEquals(0, remaining.count());
            }
        }

        @Override
        public void close() throws IOException {
            lease.close();
        }
    }

    private AcpProcessLauncher launcherReturning(AcpClientSideConnection connection) {
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.startTransient(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        ));
        return launcher;
    }

}
