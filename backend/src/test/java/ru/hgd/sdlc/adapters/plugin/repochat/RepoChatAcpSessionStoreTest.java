package ru.hgd.sdlc.adapters.plugin.repochat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.repochat.RepoChatMode;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Режим хода → ACP-политика песочницы и история только для свежей сессии. */
class RepoChatAcpSessionStoreTest {
    private final UUID chatId = UUID.randomUUID();
    private final Path sandbox = Path.of("/tmp/sandbox");
    private final Path repo = sandbox.resolve("main");
    private AcpClientSideConnection connection;
    private SettingsService settings;
    private RepoChatAcpSessionStore store;
    private final AtomicInteger spawns = new AtomicInteger();
    private AcpClientSideConnection.SessionModeState modes;

    @BeforeEach
    void setUp() {
        connection = mock(AcpClientSideConnection.class);
        when(connection.isAlive()).thenReturn(true);
        when(connection.prompt(anyString(), anyString(), any(), any(), any()))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", ""));
        settings = mock(SettingsService.class);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(600);
        when(settings.getAssistantMaxSessions()).thenReturn(4);
        when(settings.getRuntimeCodingAgent()).thenReturn("codex");
        store = new RepoChatAcpSessionStore(mock(AcpProcessLauncher.class), mock(AcpProcessManager.class),
                settings, mock(RunWorkspaceBootstrap.class), mock(AssistantAcpPort.class)) {
            @Override
            Session createSession(UUID id, Path sandboxRoot, Path repoRoot) {
                spawns.incrementAndGet();
                Session session = new Session(connection, "s-1", mock(Process.class), List.of(), null);
                session.setModes(modes);
                return session;
            }
        };
    }

    @Test
    void planUsesReadOnlyChatPolicyAndEditUsesRepoChatPolicy() {
        modes = planCapableModes();
        store.prompt(chatId, sandbox, repo, "read", null, RepoChatMode.PLAN, null, null);
        store.prompt(chatId, sandbox, repo, "edit", null, RepoChatMode.EDIT, null, null);

        verify(connection).prompt(eq("s-1"), eq("read"), eq(AcpTurnPolicy.REPO_CHAT_PLAN), any(), any());
        verify(connection).prompt(eq("s-1"), eq("edit"), eq(AcpTurnPolicy.REPO_CHAT), any(), any());
        assertThat(spawns).hasValue(1);
    }

    @Test
    void planTurnSwitchesAgentIntoItsOwnPlanModeAndEditTurnSwitchesBack() {
        modes = new AcpClientSideConnection.SessionModeState("default", List.of(
                new AcpClientSideConnection.ModeInfo("default", "Default"),
                new AcpClientSideConnection.ModeInfo("plan", "Plan")));

        store.prompt(chatId, sandbox, repo, "read", null, RepoChatMode.PLAN, null, null);
        store.prompt(chatId, sandbox, repo, "edit", null, RepoChatMode.EDIT, null, null);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(connection);
        order.verify(connection).setMode(eq("s-1"), eq("plan"), any());
        order.verify(connection).prompt(eq("s-1"), eq("read"), eq(AcpTurnPolicy.REPO_CHAT_PLAN), any(), any());
        order.verify(connection).setMode(eq("s-1"), eq("default"), any());
        order.verify(connection).prompt(eq("s-1"), eq("edit"), eq(AcpTurnPolicy.REPO_CHAT), any(), any());
    }

    @Test
    void planTurnDoesNotStartWhenAgentRefusesPlanMode() {
        modes = new AcpClientSideConnection.SessionModeState("auto", List.of(
                new AcpClientSideConnection.ModeInfo("auto", "Auto"),
                new AcpClientSideConnection.ModeInfo("read-only", "Read only")));
        org.mockito.Mockito.doThrow(new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out"))
                .when(connection).setMode(eq("s-1"), eq("read-only"), any());

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> store.prompt(chatId, sandbox, repo, "read", null, RepoChatMode.PLAN, null, null))
                .isInstanceOf(AcpRuntimeException.class)
                .hasMessageContaining("plan mode");
        verify(connection, org.mockito.Mockito.never()).prompt(anyString(), anyString(), any(), any(), any());
    }

    @Test
    void historyIsPrependedOnlyForFreshSession() {
        modes = planCapableModes();
        store.prompt(chatId, sandbox, repo, "first", "HISTORY", RepoChatMode.PLAN, null, null);
        store.prompt(chatId, sandbox, repo, "second", "HISTORY", RepoChatMode.PLAN, null, null);

        verify(connection).prompt(eq("s-1"), eq("HISTORY\n\nfirst"), any(), any(), any());
        verify(connection).prompt(eq("s-1"), eq("second"), any(), any(), any());
    }

    @Test
    void planTurnIsRefusedWhenAgentHasNoReadOnlyMode() {
        modes = null;

        assertThatThrownBy(() -> store.prompt(chatId, sandbox, repo, "read", null, RepoChatMode.PLAN, null, null))
                .isInstanceOf(AcpRuntimeException.class)
                .satisfies(ex -> assertThat(((AcpRuntimeException) ex).getErrorCode())
                        .isEqualTo("REPO_CHAT_PLAN_UNSUPPORTED"));
        verify(connection, never()).prompt(anyString(), anyString(), any(), any(), any());

        // «Правки» без режима плана работают как раньше
        store.prompt(chatId, sandbox, repo, "edit", null, RepoChatMode.EDIT, null, null);
        verify(connection).prompt(eq("s-1"), eq("edit"), eq(AcpTurnPolicy.REPO_CHAT), any(), any());
    }

    @Test
    void cancelRequestedWhileSessionStartsStopsTurnBeforePrompt() {
        modes = planCapableModes();
        AtomicBoolean cancelled = new AtomicBoolean();
        // отмена приходит, пока агент переключается в режим: соединение ещё не знает о ходе
        org.mockito.Mockito.doAnswer(invocation -> {
            cancelled.set(true);
            return null;
        }).when(connection).setMode(eq("s-1"), eq("plan"), any());

        assertThatThrownBy(() -> store.prompt(chatId, sandbox, repo, "read", null, RepoChatMode.PLAN, null,
                listener(cancelled)))
                .isInstanceOf(AcpRuntimeException.class)
                .satisfies(ex -> assertThat(((AcpRuntimeException) ex).getErrorCode()).isEqualTo("ACP_CLIENT_GONE"));
        verify(connection, never()).prompt(anyString(), anyString(), any(), any(), any());
    }

    @Test
    void cancelRaceAfterLastCheckAbortsTurnOnFirstAgentEvent() {
        AtomicBoolean cancelled = new AtomicBoolean();
        AcpTurnListener wrapped = RepoChatAcpSessionStore.cancelAware(listener(cancelled), connection);

        wrapped.onMessage("before");
        verify(connection, never()).abortActiveTurn(anyString());
        cancelled.set(true);
        wrapped.onMessage("after");
        verify(connection).abortActiveTurn("cancelled by user");
    }

    private static AcpTurnListener listener(AtomicBoolean cancelled) {
        return new AcpTurnListener() {
            @Override
            public AcpTurnPolicy turnPolicy() {
                return AcpTurnPolicy.REPO_CHAT;
            }

            @Override
            public boolean cancelRequested() {
                return cancelled.get();
            }
        };
    }

    private static AcpClientSideConnection.SessionModeState planCapableModes() {
        return new AcpClientSideConnection.SessionModeState("default", List.of(
                new AcpClientSideConnection.ModeInfo("default", "Default"),
                new AcpClientSideConnection.ModeInfo("plan", "Plan")));
    }

    @Test
    void sessionPreparingItsTurnIsNotEvictedForAnotherChat() {
        modes = planCapableModes();
        when(settings.getAssistantMaxSessions()).thenReturn(1);
        UUID otherChat = UUID.randomUUID();
        java.util.concurrent.atomic.AtomicReference<Throwable> otherResult = new java.util.concurrent.atomic.AtomicReference<>();
        // пока ход этого чата переключает режим агента (сессия ещё без активного хода), другой чат
        // упирается в лимит сессий и не должен вытеснить эту
        org.mockito.Mockito.doAnswer(invocation -> {
            try {
                store.prompt(otherChat, sandbox, repo, "other", null, RepoChatMode.EDIT, null, null);
            } catch (Throwable ex) {
                otherResult.set(ex);
            }
            return null;
        }).when(connection).setMode(eq("s-1"), eq("plan"), any());

        store.prompt(chatId, sandbox, repo, "read", null, RepoChatMode.PLAN, null, null);

        assertThat(otherResult.get()).isInstanceOf(AcpRuntimeException.class)
                .satisfies(ex -> assertThat(((AcpRuntimeException) ex).getErrorCode()).isEqualTo("REPO_CHAT_BUSY"));
        verify(connection, never()).close();
        verify(connection).prompt(eq("s-1"), eq("read"), eq(AcpTurnPolicy.REPO_CHAT_PLAN), any(), any());
    }

    @Test
    void idleSessionIsEvictedForAnotherChatOnceItsTurnEnds() {
        modes = planCapableModes();
        when(settings.getAssistantMaxSessions()).thenReturn(1);
        store.prompt(chatId, sandbox, repo, "read", null, RepoChatMode.PLAN, null, null);

        store.prompt(UUID.randomUUID(), sandbox, repo, "other", null, RepoChatMode.EDIT, null, null);

        verify(connection).close();
        assertThat(spawns.get()).isEqualTo(2);
    }

    @Test
    void settingsPathsCoverEverySupportedAgentRegardlessOfRuntimeAgent() {
        List<String> expected = List.of(".claude/settings.json", ".codex/settings.json", ".gigacode/settings.json",
                "opencode.json", ".qwen/settings.json");
        assertThat(store.agentSettingsRelativePaths()).containsExactlyInAnyOrderElementsOf(expected);
        when(settings.getRuntimeCodingAgent()).thenReturn("opencode");
        assertThat(store.agentSettingsRelativePaths()).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void historyIsKeptForNextTurnWhenFirstTurnOfFreshSessionFailsBeforePrompt() {
        modes = new AcpClientSideConnection.SessionModeState("default", List.of(
                new AcpClientSideConnection.ModeInfo("default", "Default")));

        assertThatThrownBy(() -> store.prompt(chatId, sandbox, repo, "read", "HISTORY", RepoChatMode.PLAN, null, null))
                .isInstanceOf(AcpRuntimeException.class);
        store.prompt(chatId, sandbox, repo, "edit", "HISTORY", RepoChatMode.EDIT, null, null);
        store.prompt(chatId, sandbox, repo, "again", "HISTORY", RepoChatMode.EDIT, null, null);

        assertThat(spawns).hasValue(1);
        verify(connection).prompt(eq("s-1"), eq("HISTORY\n\nedit"), eq(AcpTurnPolicy.REPO_CHAT), any(), any());
        verify(connection).prompt(eq("s-1"), eq("again"), eq(AcpTurnPolicy.REPO_CHAT), any(), any());
    }
}
