package ru.hgd.sdlc.adapters.plugin.assistant;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

class AssistantAcpSessionStoreFailedSpawnCleanupTest {
    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"initialize-error", "silent", "session-error", "session-silent"})
    @Timeout(30)
    void failedHandshakeStopsRealPeerAndDeletesWorkspace(String mode) throws Exception {
        SettingsService settings = settings();
        when(settings.getRuntimeAgentLaunchCommand("claude"))
                .thenReturn(AcpShellFixture.command(tempDir, mode));
        AcpProcessLauncher launcher = new AcpProcessLauncher(settings, new ObjectMapper(), AgentTemplateLoaderTestSupport.fromApplicationConfig());
        AcpProcessManager manager = mock(AcpProcessManager.class);
        doAnswer(call -> {
            launcher.stopProcessTree(call.getArgument(0));
            return null;
        }).when(manager).destroyProcessTree(any());
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(launcher, skills, settings, manager);
        try {
            assertFailedCreation(store, skills, manager);
            AcpShellFixture.assertStopped(tempDir);
            if (mode.startsWith("session-")) {
                verify(manager).destroyProcessTree(any());
            } else {
                verify(manager, never()).destroyProcessTree(any());
            }
        } finally {
            store.shutdown();
            AcpShellFixture.cleanup(tempDir);
        }
    }

    @Test
    void launchFailureDeletesWorkspaceWithoutClaimingProcessOwnership() throws Exception {
        SettingsService settings = settings();
        AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
        when(launcher.start(any(), any(), any(), any(), any(), any(Duration.class)))
                .thenThrow(new AcpRuntimeException("ACP_PROCESS_START_FAILED", "fixture launch failure"));
        AcpProcessManager manager = mock(AcpProcessManager.class);
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(launcher, skills, settings, manager);
        try {
            assertFailedCreation(store, skills, manager);
            verify(manager, never()).destroyProcessTree(any());
        } finally {
            store.shutdown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedNewSessionClosesConnectionAfterTreeCleanupEvenWhenCleanupThrows(boolean cleanupThrows) throws Exception {
        SettingsService settings = settings();
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        Process process = mock(Process.class);
        AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
        when(launcher.start(any(), any(), any(), any(), any(), any(Duration.class)))
                .thenReturn(new AcpProcessLauncher.StartedAcpProcess("fixture", process, connection));
        when(connection.newSession(any(), any()))
                .thenThrow(new AcpRuntimeException("ACP_REQUEST_FAILED", "fixture session failure"));
        AcpProcessManager manager = mock(AcpProcessManager.class);
        if (cleanupThrows) {
            doThrow(new IllegalStateException("fixture cleanup failure")).when(manager).destroyProcessTree(process);
        }
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(launcher, skills, settings, manager);
        try {
            assertFailedCreation(store, skills, manager);
            var order = inOrder(manager, connection);
            order.verify(manager).destroyProcessTree(process);
            order.verify(connection).close();
        } finally {
            store.shutdown();
        }
    }

    private void assertFailedCreation(AssistantAcpSessionStore store, SkillMaterializerPort skills,
                                      AcpProcessManager manager) throws Exception {
        AcpRuntimeException ex = assertThrows(AcpRuntimeException.class, () -> store.acquire("failure"));
        assertEquals("ACP_ASSISTANT_FAILED", ex.getErrorCode());
        ArgumentCaptor<Path> skillsDir = ArgumentCaptor.forClass(Path.class);
        verify(skills).materializeInto(skillsDir.capture());
        if (Files.exists(tempDir.resolve("pid.txt"))) {
            AcpShellFixture.assertStopped(tempDir);
        }
        assertFalse(Files.exists(skillsDir.getValue().getParent().getParent()), "workspace must be deleted");
        assertFalse(store.hasSessionForTest("failure"));
        verify(manager, never()).incrementAssistantLiveCount();
        verify(manager, never()).decrementAssistantLiveCount();
    }

    private static SettingsService settings() {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("claude");
        when(settings.isSupportedCodingAgent("claude")).thenReturn(true);
        when(settings.getAgentSkillsPath(org.mockito.ArgumentMatchers.any(Path.class), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> AgentTemplateLoaderTestSupport.fromApplicationConfig()
                        .skillsPath(invocation.getArgument(0), invocation.getArgument(1)));
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(3);
        when(settings.getAcpMaxLiveProcesses()).thenReturn(64);
        return settings;
    }
}
