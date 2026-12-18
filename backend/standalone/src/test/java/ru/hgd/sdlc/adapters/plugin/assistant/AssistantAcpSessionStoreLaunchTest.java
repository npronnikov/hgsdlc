package ru.hgd.sdlc.adapters.plugin.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.support.AcpShellFixture;

import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.worker;
import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.conversations;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AssistantAcpSessionStoreLaunchTest {
    private final UUID conversation = UUID.randomUUID();
    @TempDir
    Path tempDir;

    @Test
    @Timeout(30)
    void launchesInRuntimeEnvironmentAndReusesInitializedSession() throws Exception {
        SettingsService settings = mock(SettingsService.class);
        AcpProcessSettings acpSettings = mock(AcpProcessSettings.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("claude");
        when(acpSettings.getRuntimeAgentLaunchCommand("claude"))
                .thenReturn(AcpShellFixture.command(tempDir, "success"));
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(3);
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAcpMaxLiveProcesses()).thenReturn(64);
        AcpProcessLauncher launcher = new AcpProcessLauncher(acpSettings, new ObjectMapper());
        AcpProcessManager manager = mock(AcpProcessManager.class);
        doAnswer(call -> {
            launcher.stopProcessTree(call.getArgument(0));
            return null;
        }).when(manager).destroyProcessTree(any());
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(launcher, skills, settings, manager, mock(AppLogTailService.class),
                worker(tempDir), conversations(), new RunActivityRegistry());
        try {
            store.acquire(conversation.toString());
            store.acquire(conversation.toString());

            var models = store.chatModels(conversation.toString());
            assertEquals("fixture-model", models.currentModelId());
            assertEquals("Fixture", models.availableModels().getFirst().name());
            var requests = Files.readAllLines(tempDir.resolve("requests.jsonl"));
            assertEquals(2, requests.size(), "reuse must not repeat initialize or session/new");
            ObjectMapper mapper = new ObjectMapper();
            assertEquals("initialize", mapper.readTree(requests.get(0)).path("method").asText());
            var sessionRequest = mapper.readTree(requests.get(1));
            assertEquals("session/new", sessionRequest.path("method").asText());
            var environment = Files.readAllLines(tempDir.resolve("environment.txt"));
            assertEquals(AssistantAcpSessionStore.conversationActivityId(conversation), UUID.fromString(environment.get(0)));
            Path workspace = Path.of(sessionRequest.path("params").path("cwd").asText());
            assertEquals(workspace, Path.of(environment.get(1)));
            assertEquals(tempDir.toRealPath().resolve("assistant").resolve(conversation.toString()), workspace.getParent());
            // при создании сессии материализуются только обычные скиллы: админские
            // приезжают per-turn через refreshAdminArtifacts под гейтом canViewAppLogs
            verify(skills).materializeInto(workspace.resolve(".claude/skills"));
            verify(manager).acquireAssistantSlot(org.mockito.ArgumentMatchers.any());
        } finally {
            store.shutdown();
            AcpShellFixture.cleanup(tempDir);
        }
    }

    @ParameterizedTest
    @CsvSource({"3, 3", "600, 240"})
    void handshakeKeepsSeparateBoundedTimeoutsAndReturnedSession(int turnSeconds, int handshakeSeconds) throws Exception {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("codex");
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(turnSeconds);
        AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        Process process = mock(Process.class);
        Duration timeout = Duration.ofSeconds(handshakeSeconds);
        when(launcher.start(eq("codex"), any(), any(), eq(List.of()), eq(Map.of()), eq(timeout)))
                .thenReturn(new AcpProcessLauncher.StartedAcpProcess("fixture", process, connection));
        when(connection.newSession(any(), eq(timeout)))
                .thenReturn(new AcpClientSideConnection.SessionResult("returned-session", null));
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AcpProcessManager manager = mock(AcpProcessManager.class);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(launcher, skills, settings, manager, mock(AppLogTailService.class),
                worker(tempDir), conversations(), new RunActivityRegistry());
        AssistantAcpSessionStore.RawSession raw = store.createSession(conversation.toString());
        try {
            assertEquals("returned-session", raw.sessionId());
            assertSame(connection, raw.connection());
            assertEquals(tempDir.toRealPath().resolve("assistant").resolve(conversation.toString()), raw.workspace().getParent());
            verify(launcher).start(eq("codex"), eq(raw.workspace()),
                    eq(AssistantAcpSessionStore.conversationActivityId(conversation)), eq(List.of()), eq(Map.of()), eq(timeout));
            verify(connection, never()).initialize(any());
            verify(connection).newSession(raw.workspace(), timeout);
            verify(skills).materializeInto(raw.workspace().resolve(".codex/skills"));
        } finally {
            try (var paths = Files.walk(raw.workspace())) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

}
