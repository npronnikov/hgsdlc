package ru.hgd.sdlc.adapters.plugin.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.model.AssistantTurnDetails;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAgentSessions;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAgentSessions.State;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.conversations;
import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.worker;

class AssistantAcpSessionStoreResumeTest {
    private static final AssistantTurnDetails EMPTY_DETAILS = new AssistantTurnDetails(List.of(), List.of(), null, null);
    @TempDir Path temp;
    private final UUID conversation = UUID.randomUUID();
    private final String key = conversation.toString();
    private final AssistantAgentSessions sessions = mock(AssistantAgentSessions.class);
    private final AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
    private final AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
    private final AcpProcessManager manager = mock(AcpProcessManager.class);
    private final SkillMaterializerPort skills = mock(SkillMaterializerPort.class);
    private final AppLogTailService appLogs = mock(AppLogTailService.class);

    @Test
    @Timeout(30)
    void processRestartRestoresCheckpointOnEmptyDiskWithoutReplayingHistoryOrDuplicatingReply() throws Exception {
        Path calls = temp.resolve("calls.jsonl");
        Path script = Files.writeString(temp.resolve("peer.sh"), """
                cwd=$HGSDLC_ACP_WORKSPACE_ROOT
                if [[ "$OSTYPE" == msys* || "$OSTYPE" == cygwin* ]]; then cwd="${cwd,,}"; fi
                dir="$QWEN_RUNTIME_DIR/projects/${cwd//[^a-zA-Z0-9]/-}/chats"
                file="$dir/fixture.jsonl"
                chunk() {
                  printf '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"fixture","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"%s"}}}}\\n' "$1"
                }
                while IFS= read -r -t 10 request; do
                  printf '%s\\n' "$request" >> "$calls"
                  case "$request" in
                    *'"method":"initialize"'*)
                      echo '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":true}}}' ;;
                    *'"method":"session/new"'*)
                      mkdir -p "$dir"
                      echo '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"fixture"}}' ;;
                    *'"method":"session/load"'*)
                      [[ -s "$file" ]] || exit 5
                      chunk OLD
                      echo '{"jsonrpc":"2.0","id":2,"result":{}}' ;;
                    *'"method":"session/prompt"'*)
                      if [[ -s "$file" ]]; then
                        read -r state < "$file"
                        [[ "$state" == *'MARK-385'* && "$request" != *'MARK-385'* ]] || exit 6
                        chunk MARK-
                        chunk 385
                      else
                        [[ "$request" == *'MARK-385'* ]] || exit 7
                        echo '{"sessionId":"fixture","memory":"MARK-385"}' > "$file"
                        chunk saved
                      fi
                      echo '{"jsonrpc":"2.0","id":3,"result":{"stopReason":"end_turn"}}' ;;
                  esac
                done
                """);
        var acp = mock(AcpProcessSettings.class);
        when(acp.getRuntimeAgentLaunchCommand("qwen")).thenReturn("calls=" + quote(calls) + "; . " + quote(script));
        var realLauncher = new AcpProcessLauncher(acp, new ObjectMapper());
        doAnswer(call -> {
            // This peer is the shell itself. Confirm its exit before inspecting the checkpoint.
            Process peer = call.getArgument(0);
            peer.destroy();
            assertTrue(peer.waitFor(3, TimeUnit.SECONDS));
            return null;
        }).when(manager).destroyProcessTree(any());
        var saved = new AtomicReference<byte[]>();
        doAnswer(call -> {
            saved.set(call.getArgument(2));
            return null;
        }).when(sessions).checkpoint(eq(conversation), eq("fixture"), any());
        var firstDisk = Files.createDirectory(temp.resolve("workerA"));
        var first = store(realLauncher, firstDisk);
        try (var turn = first.openTurn(key)) {
            var context = first.acquire(key);
            assertTrue(context.freshlyCreated());
            context.dedup().record("sent-block", 32);
            assertEquals("saved", first.ask(key, "remember MARK-385", null));
        }
        first.shutdown();
        assertNotNull(saved.get());
        assertFalse(Files.exists(firstDisk.resolve("assistant").resolve(key).resolve("session")));
        when(sessions.find(conversation)).thenReturn(Optional.of(new State("qwen", "fixture", saved.get(), null, 1)));
        var second = store(realLauncher, Files.createDirectory(temp.resolve("workerB")));
        List<String> chunks = new ArrayList<>();
        String next = "recall " + "ю".repeat(33_000);
        try (var turn = second.openTurn(key)) {
            var context = second.acquire(key);
            assertFalse(context.freshlyCreated());
            assertTrue(context.dedup().seen("sent-block"));
            assertEquals("end_turn", second.askStreaming(key, next, null, new AcpTurnListener() {
                @Override public AcpTurnPolicy turnPolicy() { return AcpTurnPolicy.ASK_AGENT; }
                @Override public void onMessage(String chunk) { chunks.add(chunk); }
            }));
        }
        second.shutdown();
        assertEquals(List.of("MARK-", "385"), chunks);
        var order = inOrder(sessions);
        order.verify(sessions).start(conversation, "qwen", "fixture");
        order.verify(sessions).beforePrompt(conversation, "fixture", null, "remember MARK-385", 0);
        order.verify(sessions).checkpoint(eq(conversation), eq("fixture"), any());
        order.verify(sessions).finishPrompt(conversation, "fixture", "saved", true, EMPTY_DETAILS);
        order.verify(sessions).beforePrompt(conversation, "fixture", null, next, 1);
        order.verify(sessions).checkpoint(eq(conversation), eq("fixture"), any());
        order.verify(sessions).finishPrompt(conversation, "fixture", "MARK-385", true, EMPTY_DETAILS);
        verify(sessions, times(1)).start(any(), any(), any());
        var json = new ObjectMapper();
        var requests = Files.readAllLines(calls);
        var methods = new ArrayList<String>();
        for (String request : requests) methods.add(json.readTree(request).path("method").asText());
        assertEquals(List.of("initialize", "session/new", "session/prompt", "initialize",
                "session/load", "session/prompt"), methods);
        assertEquals("fixture", json.readTree(requests.get(4)).at("/params/sessionId").asText());
        assertEquals(next, json.readTree(requests.getLast()).at("/params/prompt/0/text").asText());
    }

    private static String quote(Path path) {
        return "'" + path.toString().replace('\\', '/').replace("'", "'\\''") + "'";
    }

    @Test
    void missingLoadCapabilityNeverSendsOrStartsAnotherSession() {
        var store = loadedStore();
        when(connection.supportsSessionLoad()).thenReturn(false);
        try (var turn = store.openTurn(key)) {
            var error = assertThrows(AcpRuntimeException.class, () -> store.ask(key, "hello", null));
            assertEquals("ACP_ASSISTANT_SESSION_UNAVAILABLE", error.getErrorCode());
        }
        verify(connection, never()).newSession(any(), any());
        verify(connection, never()).loadSession(any(), any(), any());
        verify(connection, never()).prompt(any(), any(), any(), any(), any());
        verify(sessions, never()).start(any(), any(), any());
        verify(sessions, never()).beforePrompt(any(), any(), any(), any(), anyLong());
        verify(manager).releaseAssistantSlot(any());
    }

    @Test
    void staleRevisionDoesNotFinishAnotherWorkersPrompt() {
        var store = loadedStore();
        doThrow(new ConflictException("stale")).when(sessions)
                .beforePrompt(conversation, "fixture", "requested", "hello", 3);
        try (var turn = store.openTurn(key)) {
            assertThrows(ConflictException.class, () -> store.ask(key, "hello", "requested"));
        }
        verify(connection).setModel(eq("fixture"), eq("requested"), any());
        verify(connection, never()).prompt(any(), any(), any(), any(), any());
        verify(sessions, never()).finishPrompt(any(), any(), any(), anyBoolean(), any());
    }

    @Test
    void agentCreatedFilesAreNotRecordedAsGrantedWorkspaceMaterials() {
        var store = loadedStore();
        when(connection.loadSession(any(), eq("fixture"), any())).thenAnswer(call -> {
            Path workspace = call.getArgument(0);
            Files.writeString(Files.createDirectories(workspace.resolve("logs")).resolve("app.log"), "private");
            Files.writeString(Files.createDirectories(workspace.resolve("benchmark-context")).resolve("index.json"), "{}");
            Files.writeString(Files.createDirectories(workspace.resolve(".qwen/skills/app-logs")).resolve("SKILL.md"), "");
            Files.writeString(Files.createDirectories(workspace.resolve(".qwen/skills/forged")).resolve("SKILL.md"), "");
            return new AcpClientSideConnection.SessionResult("fixture", null);
        });
        when(connection.prompt(any(), any(), any(), any(), any()))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "answer"));
        try (var turn = store.openTurn(key)) {
            assertEquals("answer", store.ask(key, "hello", null));
        }
        verify(sessions).finishPrompt(conversation, "fixture", "answer", true, EMPTY_DETAILS);
    }

    @Test
    void onlyPublishedFilesAndSanitizedTurnMetadataAreRecorded() {
        var store = loadedStore();
        doAnswer(call -> {
            Path root = call.getArgument(0);
            Files.writeString(Files.createDirectories(root.resolve("flow")).resolve("SKILL.md"), "flow instructions");
            Files.createDirectories(root.resolve("incomplete"));
            return null;
        }).when(skills).materializeInto(any());
        doAnswer(call -> {
            Path root = call.getArgument(0);
            Files.writeString(Files.createDirectories(root.resolve("app-logs")).resolve("SKILL.md"), "log instructions");
            return null;
        }).when(skills).materializeAdminSkillsInto(any());
        doAnswer(call -> {
            Path root = call.getArgument(0);
            Files.writeString(Files.createDirectories(root.resolve("logs")).resolve("app.log"), "private logs");
            return null;
        }).when(appLogs).writeWorkspaceSnapshot(any());
        when(connection.prompt(any(), any(), any(), any(), any())).thenAnswer(call -> {
            var listener = call.getArgument(3, AcpTurnListener.class);
            listener.onThought("internal");
            listener.onToolCall("private ID", "private title", "read", "pending");
            listener.onToolCallUpdate("private ID", "completed");
            listener.onToolCall("private ID 2", "private title", "private kind", "private status");
            var usage = new TokenUsage(321, 54, 0, 0, 0, 0, 375, true, 1, 0, Map.of());
            listener.onUsage(usage, "update");
            listener.onUsage(usage, "prompt");
            listener.onUsage(new TokenUsage(900, 100, 0, 0, 0, 0, 1000, true, 1, 0, Map.of("cumulative", true)), "session");
            listener.onUsage(TokenUsage.unknown(), "unknown");
            return new AcpClientSideConnection.PromptTurnResult("end_turn", "answer");
        });
        String artifact = UUID.randomUUID() + "-stdout-0.txt";
        try (var turn = store.openTurn(key)) {
            store.acquire(key);
            store.refreshAdminArtifacts(key);
            store.replaceBenchmarkArtifacts(key, Map.of(UUID.randomUUID() + "-stderr-tail.txt", "old"));
            store.replaceBenchmarkArtifacts(key, Map.of("index.json", "{}", artifact, "output", "auth.json", "secret"));
            assertEquals("answer", store.ask(key, "hello", null));
        }
        var expected = new AssistantTurnDetails(List.of(".qwen/skills/app-logs/SKILL.md", ".qwen/skills/flow/SKILL.md",
                "benchmark-context/" + artifact, "benchmark-context/index.json", "logs/app.log"),
                List.of("read:completed", "other:unknown"), 321L, 54L);
        verify(sessions).finishPrompt(conversation, "fixture", "answer", true, expected);
    }

    @Test
    void checkpointFailureFailsClosedAndPreservesAnswer() {
        var store = loadedStore();
        when(connection.prompt(any(), any(), any(), any(), any()))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "answer"));
        doThrow(new IllegalStateException("store error")).when(sessions).checkpoint(any(), any(), any());
        try (var turn = store.openTurn(key)) {
            var error = assertThrows(AcpRuntimeException.class, () -> store.ask(key, "hello", null));
            assertEquals("ACP_ASSISTANT_CHECKPOINT_FAILED", error.getErrorCode());
        }
        var order = inOrder(connection, sessions);
        order.verify(connection).setModel(eq("fixture"), eq("previous"), any());
        order.verify(connection).prompt(eq("fixture"), eq("hello"), any(), any(), any());
        order.verify(connection).close();
        order.verify(sessions).checkpoint(any(), any(), any());
        order.verify(sessions).finishPrompt(conversation, "fixture", "answer", false, EMPTY_DETAILS);
        verify(connection).prompt(any(), any(), any(), any(), any());
        verify(manager).releaseAssistantSlot(any());
    }

    @Test
    void timeoutPreservesOnlyPartialResponseAndDoesNotRetryQuestion() {
        var store = loadedStore();
        when(connection.prompt(any(), any(), any(), any(), any())).thenAnswer(call -> {
            call.getArgument(3, AcpTurnListener.class).onMessage("part");
            throw new AcpRuntimeException("ACP_TIMEOUT", "no response");
        });
        try (var turn = store.openTurn(key)) {
            var failure = assertThrows(AcpRuntimeException.class, () -> store.ask(key, "hello", null));
            assertEquals("ACP_ASSISTANT_CHECKPOINT_FAILED", failure.getErrorCode());
        }
        verify(sessions).finishPrompt(conversation, "fixture", "part", false, EMPTY_DETAILS);
        verify(connection).prompt(any(), any(), any(), any(), any());
        verify(sessions, never()).checkpoint(any(), any(), any());
    }

    @Test
    void selectorKeepsTheModelAfterRestartWithoutLoadingAgentState() {
        when(sessions.selectedModel(conversation)).thenReturn(Optional.of("previous"));
        assertEquals("previous", store(launcher, temp).chatModels(key).currentModelId());
        verifyNoInteractions(launcher);
        verify(sessions, never()).find(any());
    }

    private AssistantAcpSessionStore loadedStore() {
        when(launcher.startAssistant(any(), any(), any(), any()))
                .thenReturn(new AcpProcessLauncher.StartedAcpProcess("peer", mock(Process.class), connection));
        when(connection.isAlive()).thenReturn(true);
        when(connection.supportsSessionLoad()).thenReturn(true);
        when(connection.loadSession(any(), eq("fixture"), any()))
                .thenReturn(new AcpClientSideConnection.SessionResult("fixture", null));
        when(sessions.find(conversation)).thenReturn(Optional.of(new State("qwen", "fixture", null, "previous", 3)));
        return store(launcher, temp);
    }

    private AssistantAcpSessionStore store(AcpProcessLauncher launcher, Path root) {
        var settings = mock(SettingsService.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("qwen");
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(5);
        var store = new AssistantAcpSessionStore(launcher, skills, settings,
                manager, appLogs, worker(root), conversations(), new RunActivityRegistry());
        store.setAgentSessions(sessions);
        return store;
    }
}
