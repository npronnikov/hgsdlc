package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher.StartedAcpProcess;
import ru.hgd.sdlc.adapters.plugin.shared.OpenCodeRunMarker;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OpenCodeSessionCleanupTest {
    private final AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
    private final AcpProcessManager manager = mock(AcpProcessManager.class);
    private final AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
    private final StartedAcpProcess started = new StartedAcpProcess("opencode acp", null, connection);
    private final OpenCodeSessionCleanup cleanup = new OpenCodeSessionCleanup(launcher, manager);
    private final ObjectMapper json = new ObjectMapper();
    private final UUID slot = UUID.randomUUID();
    private final Path root = Path.of("/volume/runs/A").toAbsolutePath();

    @BeforeEach
    void prepare() {
        when(manager.acquireTransientSlot()).thenReturn(slot);
        when(launcher.startOpenCodeCleanup(any(), any(), eq("digest"), any())).thenReturn(started);
    }

    private ObjectNode page(String cursor, String... ids) {
        var result = json.createObjectNode();
        var rows = result.putArray("sessions");
        for (String id : ids) rows.addObject().put("sessionId", id).put("cwd", root.toString());
        if (cursor != null) result.put("nextCursor", cursor);
        return result;
    }

    @Test
    void profileIdentitySurvivesFirstDatabaseCreationButNotRetargeting(@TempDir Path home) throws Exception {
        var env = Map.of("HOME", home.toString());
        var link = Files.createDirectories(home.resolve(".local/share")).resolve("opencode");
        Files.createSymbolicLink(link, Files.createDirectory(home.resolve("first")));
        String digest = OpenCodeRunMarker.digest("opencode acp", env);
        Files.createFile(link.resolve("opencode.db"));
        assertThat(OpenCodeRunMarker.digest("opencode acp", env)).isEqualTo(digest);
        Files.delete(link);
        Files.createSymbolicLink(link, Files.createDirectory(home.resolve("second")));
        assertThat(OpenCodeRunMarker.digest("opencode acp", env)).isNotEqualTo(digest);
    }

    @Test
    void collectsAllPagesBeforeDeletingOnlyExactMatchesThenVerifies() throws Exception {
        var first = page("p2", "one");
        for (var other : List.of(root.resolve("sub"), root.resolveSibling("A-old"), root.resolveSibling("B"))) {
            first.withArray("sessions").addObject().put("sessionId", other.getFileName().toString()).put("cwd", other.toString());
        }
        var end = page(null, "one", "two");
        when(connection.listSessions(eq(root), isNull(), any())).thenReturn(first, page(null));
        when(connection.listSessions(eq(root), eq("p2"), any())).thenReturn(page("p3"));
        when(connection.listSessions(eq(root), eq("p3"), any())).thenReturn(end);
        cleanup.clean(root, "digest", () -> true);
        var order = inOrder(connection);
        order.verify(connection).requireOpenCodeSessionCleanup();
        order.verify(connection).listSessions(eq(root), isNull(), any());
        order.verify(connection).listSessions(eq(root), eq("p2"), any());
        order.verify(connection).listSessions(eq(root), eq("p3"), any());
        order.verify(connection).deleteSession(eq("one"), any());
        order.verify(connection).deleteSession(eq("two"), any());
        order.verify(connection).listSessions(eq(root), isNull(), any());
        verifyNoMoreInteractions(connection);
        verify(launcher).stop(started);
        verify(manager).releaseTransientSlot(slot);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"sessions\":[{}]}", "{\"sessions\":[],\"nextCursor\":\"again\"}",
            "{\"sessions\":[{\"sessionId\":\"one\",\"cwd\":\"/different\"}]}"})
    void failsBeforeDeletionOnIncompleteOrAmbiguousResults(String invalid) throws Exception {
        when(connection.listSessions(eq(root), nullable(String.class), any()))
                .thenReturn(page("again", "one"), json.readTree(invalid));
        assertThatThrownBy(() -> cleanup.clean(root, "digest", () -> true)).isInstanceOf(IOException.class);
        verify(connection, never()).deleteSession(any(), any());
        verify(manager).releaseTransientSlot(slot);
    }

    @Test
    void lostAdmissionStopsFurtherDeletes() {
        var admitted = new AtomicBoolean(true);
        when(connection.listSessions(eq(root), isNull(), any())).thenReturn(page(null, "one", "two"));
        doAnswer(call -> { admitted.set(false); return null; }).when(connection).deleteSession(eq("one"), any());
        assertThatThrownBy(() -> cleanup.clean(root, "digest", admitted::get)).isInstanceOf(IOException.class);
        verify(connection, never()).deleteSession(eq("two"), any());
    }

    @Test
    void partialFailureIsSanitizedAndRetryChecksRemainingSessions() throws Exception {
        when(connection.listSessions(eq(root), isNull(), any())).thenReturn(
                page(null, "one", "two"), page(null, "two"), page(null, "two"), page(null, "two"), page(null));
        doThrow(new AcpRuntimeException("ACP_TIMEOUT", "secret"))
                .doThrow(new AcpRuntimeException("ACP_REQUEST_FAILED", "secret", Map.of("agent_error_code", -32002)))
                .doNothing().when(connection).deleteSession(eq("two"), any());
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> cleanup.clean(root, "digest", () -> true))
                    .isInstanceOf(IOException.class).hasMessageNotContaining("secret").hasNoCause();
        }
        cleanup.clean(root, "digest", () -> true);
        verify(connection).deleteSession(eq("one"), any());
        verify(connection, times(3)).deleteSession(eq("two"), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unconfirmedExitKeepsSlotAndTemporaryDirectoryUntilReaped(boolean duringStart) throws Exception {
        var pending = new AcpProcessLauncher.ManagedStopUnconfirmed(started,
                new AcpRuntimeException("ACP_TIMEOUT", "pending"));
        if (duringStart) {
            when(launcher.startOpenCodeCleanup(any(), any(), eq("digest"), any())).thenThrow(pending);
        } else {
            when(connection.listSessions(any(), isNull(), any())).thenReturn(page(null));
            doThrow(pending).when(launcher).stop(started);
        }
        assertThatThrownBy(() -> cleanup.clean(root, "digest", () -> true)).isInstanceOf(IOException.class);
        var directory = ArgumentCaptor.forClass(Path.class);
        verify(launcher).startOpenCodeCleanup(directory.capture(), any(), eq("digest"), any());
        assertThat(directory.getValue()).isDirectory();
        verify(manager, never()).releaseTransientSlot(any());
        var callback = ArgumentCaptor.forClass(Runnable.class);
        verify(launcher).deferCleanup(eq(started), callback.capture());
        callback.getValue().run();
        assertThat(directory.getValue()).doesNotExist();
        verify(manager).releaseTransientSlot(slot);
    }

    @Test
    void busySlotDoesNotStartProcess() {
        when(manager.acquireTransientSlot()).thenThrow(new AcpRuntimeException("ACP_PROCESS_LIMIT_REACHED", "busy"));
        assertThatThrownBy(() -> cleanup.clean(root, "digest", () -> true)).isInstanceOf(IOException.class);
        verifyNoInteractions(launcher);
    }
}
