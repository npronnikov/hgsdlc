package ru.hgd.sdlc.adapters.plugin.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.support.AcpShellFixture;

import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.time.Duration;

import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.worker;
import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.conversations;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AssistantAcpSessionStoreFailedSpawnCleanupTest {
    private final String conversation = UUID.randomUUID().toString();
    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"initialize-error", "silent", "session-error", "session-silent"})
    @Timeout(30)
    void failedHandshakeStopsRealPeerAndDeletesWorkspace(String mode) throws Exception {
        SettingsService settings = settings();
        AcpProcessSettings acpSettings = mock(AcpProcessSettings.class);
        when(acpSettings.getRuntimeAgentLaunchCommand("claude"))
                .thenReturn(AcpShellFixture.command(tempDir, mode));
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
        when(launcher.startTransient(any(), any(), any(), any(), any(Duration.class)))
                .thenThrow(new AcpRuntimeException("ACP_PROCESS_START_FAILED", "fixture launch failure"));
        AcpProcessManager manager = mock(AcpProcessManager.class);
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(launcher, skills, settings, manager, mock(AppLogTailService.class),
                worker(tempDir), conversations(), new RunActivityRegistry());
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
        when(launcher.startTransient(any(), any(), any(), any(), any(Duration.class)))
                .thenReturn(new AcpProcessLauncher.StartedAcpProcess("fixture", process, connection));
        when(connection.newSession(any(), any()))
                .thenThrow(new AcpRuntimeException("ACP_REQUEST_FAILED", "fixture session failure"));
        AcpProcessManager manager = mock(AcpProcessManager.class);
        if (cleanupThrows) {
            doThrow(new IllegalStateException("fixture cleanup failure")).when(manager).destroyProcessTree(process);
        }
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(launcher, skills, settings, manager, mock(AppLogTailService.class),
                worker(tempDir), conversations(), new RunActivityRegistry());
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
        AcpRuntimeException ex = assertThrows(AcpRuntimeException.class, () -> store.acquire(conversation));
        assertEquals("ACP_ASSISTANT_FAILED", ex.getErrorCode());
        ArgumentCaptor<Path> skillsDir = ArgumentCaptor.forClass(Path.class);
        verify(skills).materializeInto(skillsDir.capture());
        if (Files.exists(tempDir.resolve("pid.txt"))) {
            AcpShellFixture.assertStopped(tempDir);
        }
        Path workspace = skillsDir.getValue().getParent().getParent();
        assertEquals(tempDir.toRealPath().resolve("assistant").resolve(conversation), workspace.getParent());
        assertFalse(Files.exists(workspace), "workspace must be deleted");
        assertFalse(store.hasSessionForTest(conversation));
        verify(manager).acquireAssistantSlot(org.mockito.ArgumentMatchers.any());
        verify(manager).releaseAssistantSlot(org.mockito.ArgumentMatchers.any());
    }

    private static SettingsService settings() {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(1);
        when(settings.getAcpMaxLiveProcesses()).thenReturn(64);
        return settings;
    }
}
