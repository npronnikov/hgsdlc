package ru.hgd.sdlc.adapters.plugin.assistant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.settings.SettingsService;

import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;

import java.nio.file.Path;
import java.util.UUID;

import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.worker;
import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.conversations;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * refreshAdminArtifacts — срез лога и admin-only скиллы в воркспейс живой сессии.
 * Инварианты: без сессии/null-ключа — тихий no-op без обращения к хвосту лога;
 * живая сессия — снапшот и скиллы пишутся в её воркспейс; ошибка записи НЕ роняет
 * user-turn. Сам гейт canViewAppLogs — на контроллере (AssistantControllerAppLogsGateTest).
 */
class AssistantAcpSessionStoreAppLogsTest {
    private final String conversation = UUID.randomUUID().toString();

    @TempDir
    Path workspace;

    @Test
    void refreshWithoutLiveSessionIsQuietNoOp() {
        AppLogTailService appLogs = mock(AppLogTailService.class);
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AssistantAcpSessionStore store = newStore(mock(AcpClientSideConnection.class), appLogs, skills);

        assertDoesNotThrow(() -> store.refreshAdminArtifacts(conversation));

        // нет живой сессии → хвост лога и скиллы вообще не трогаются
        verifyNoInteractions(appLogs);
        verifyNoInteractions(skills);
    }

    @Test
    void refreshWritesLogSnapshotAndAdminSkillsIntoLiveSessionWorkspace() {
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        when(connection.isAlive()).thenReturn(true);
        AppLogTailService appLogs = mock(AppLogTailService.class);
        SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
        AssistantAcpSessionStore store = newStore(connection, appLogs, skills);

        store.acquire(conversation); // spawn через seam: живая сессия в temp-воркспейсе

        store.refreshAdminArtifacts(conversation);
        verify(appLogs).writeWorkspaceSnapshot(workspace);
        // settings не заявляют кодинг-агента → дефолт claude → .claude/skills
        verify(skills).materializeAdminSkillsInto(workspace.resolve(".claude/skills"));
    }

    @Test
    void refreshSurvivesSnapshotFailureWithoutBreakingTurn() {
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        when(connection.isAlive()).thenReturn(true);
        AppLogTailService appLogs = mock(AppLogTailService.class);
        doThrow(new IllegalStateException("disk gone")).when(appLogs).writeWorkspaceSnapshot(any());
        AssistantAcpSessionStore store = newStore(connection, appLogs, mock(SkillMaterializerPort.class));

        store.acquire(conversation);

        assertDoesNotThrow(() -> store.refreshAdminArtifacts(conversation),
                "the snapshot is auxiliary; it must never fail the user turn");
    }

    @Test
    void benchmarkSnapshotsReplacePriorAttemptAndClearOnNavigation() throws Exception {
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        when(connection.isAlive()).thenReturn(true);
        var store = newStore(connection, mock(AppLogTailService.class), mock(SkillMaterializerPort.class));
        store.acquire(conversation);
        store.replaceBenchmarkArtifacts(conversation, java.util.Map.of("old.txt", "old attempt"));
        store.replaceBenchmarkArtifacts(conversation, java.util.Map.of("new.txt", "new attempt"));
        org.junit.jupiter.api.Assertions.assertFalse(java.nio.file.Files.exists(workspace.resolve("benchmark-context/old.txt")));
        org.junit.jupiter.api.Assertions.assertEquals("new attempt", java.nio.file.Files.readString(workspace.resolve("benchmark-context/new.txt")));
        store.replaceBenchmarkArtifacts(conversation, java.util.Map.of());
        org.junit.jupiter.api.Assertions.assertFalse(java.nio.file.Files.exists(workspace.resolve("benchmark-context")));
    }

    @Test
    void benchmarkSnapshotDoesNotWriteThroughAgentCreatedSymlink() throws Exception {
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        when(connection.isAlive()).thenReturn(true);
        var store = newStore(connection, mock(AppLogTailService.class), mock(SkillMaterializerPort.class));
        store.acquire(conversation);
        Path target = java.nio.file.Files.createDirectory(workspace.resolve("untouched"));
        java.nio.file.Files.writeString(target.resolve("keep.txt"), "keep");
        java.nio.file.Files.createSymbolicLink(workspace.resolve("benchmark-context"), target);
        store.replaceBenchmarkArtifacts(conversation, java.util.Map.of("index.json", "{}"));
        org.junit.jupiter.api.Assertions.assertEquals("keep", java.nio.file.Files.readString(target.resolve("keep.txt")));
        org.junit.jupiter.api.Assertions.assertFalse(java.nio.file.Files.exists(target.resolve("index.json")));
    }

    /** Стор с spawn-seam: createSession отдаёт RawSession с живым mock-соединением в temp-воркспейсе. */
    private AssistantAcpSessionStore newStore(
            AcpClientSideConnection connection, AppLogTailService appLogs, SkillMaterializerPort skills) {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAcpMaxLiveProcesses()).thenReturn(2);
        return new AssistantAcpSessionStore(
                mock(AcpProcessLauncher.class),
                skills,
                settings,
                mock(AcpProcessManager.class),
                appLogs, worker(workspace), conversations(), new RunActivityRegistry()) {
            @Override
            RawSession createSession(String key) throws Exception {
                return new RawSession(connection, "session-id", null, workspace, mock(Process.class));
            }
        };
    }
}
