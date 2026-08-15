package ru.hgd.sdlc.adapters.plugin.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Failed-spawn cleanup (LEAK-1): the process tree and temp workspace must not
 * survive a spawn whose ACP handshake fails or times out. Runs the REAL
 * createSession path with a real trivial OS process, only the launch command
 * is a canned fake.
 */
class AssistantAcpSessionStoreFailedSpawnCleanupTest {

    @TempDir
    Path tempDir;

    private static SettingsService settings(int turnTimeoutSeconds) {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAssistantStalenessMarginTokens()).thenReturn(130000);
        when(settings.getAssistantCharsPerToken()).thenReturn(3);
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(turnTimeoutSeconds);
        when(settings.getAcpMaxLiveProcesses()).thenReturn(64);
        return settings;
    }

    @Test
    @Timeout(30)
    void failedInitializeDestroysProcessTreeAndDeletesWorkspace() {
        // "sleep 1": a real process that never speaks ACP — initialize() fails when it terminates.
        assertFailedSpawnCleansUp(settings(180), "sleep 1");
    }

    @Test
    @Timeout(30)
    void failedNewSessionDestroysProcessTreeAndDeletesWorkspace() {
        // Answers the initialize request (id=1), then dies: initialize() succeeds, newSession() fails.
        assertFailedSpawnCleansUp(
                settings(180),
                "printf '%s\\n' '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":1}}'; sleep 1");
    }

    @Test
    @Timeout(60)
    void muteAgentHandshakeTimesOutAndCleansUp() {
        // Alive but silent on stdout: without a handshake bound the store monitor would block forever.
        assertFailedSpawnCleansUp(settings(2), "sleep 30");
    }

    private void assertFailedSpawnCleansUp(SettingsService settings, String command) {
        when(settings.getRuntimeAgentLaunchCommand("claude")).thenReturn(command);
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AcpProcessManager pm = mock(AcpProcessManager.class);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(
                new ObjectMapper(), skills, settings, pm);

        AcpRuntimeException ex = assertThrows(AcpRuntimeException.class, () -> store.acquire("leak"));

        assertEquals("ACP_ASSISTANT_FAILED", ex.getErrorCode());
        ArgumentCaptor<Process> processCaptor = ArgumentCaptor.forClass(Process.class);
        verify(pm).destroyProcessTree(processCaptor.capture());
        assertTrue(processCaptor.getValue().pid() > 0, "a real OS process was spawned");
        ArgumentCaptor<Path> skillsDirCaptor = ArgumentCaptor.forClass(Path.class);
        verify(skills).materializeInto(skillsDirCaptor.capture());
        Path workspace = skillsDirCaptor.getValue().getParent().getParent();
        assertFalse(Files.exists(workspace), "temp workspace is deleted after the failed spawn");
        verify(pm, never()).incrementAssistantLiveCount();
        assertFalse(store.hasSessionForTest("leak"), "the half-created session is never registered");
    }
}
