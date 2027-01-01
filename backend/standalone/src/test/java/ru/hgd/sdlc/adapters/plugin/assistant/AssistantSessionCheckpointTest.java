package ru.hgd.sdlc.adapters.plugin.assistant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore.SessionDedupState;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class AssistantSessionCheckpointTest {
    @TempDir Path temp;

    @ParameterizedTest
    @ValueSource(strings = {"codex", "qwen", "gigacode", "claude"})
    void restoresOnlyTheNativeTranscriptToAnEmptyVolume(String agent) throws IOException {
        var workspace = Files.createDirectory(temp.resolve("first")).toRealPath();
        var storage = workspace.resolve(RunWorkspacePaths.AGENT_STORAGE.get(agent));
        Path file = transcript(agent, workspace);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"sessionId\":\"chat\",\"text\":\"first question\"}\n");
        Files.writeString(storage.resolve("auth.json"), "forbidden-profile-marker");
        Files.writeString(storage.resolve(".credentials.json"), "forbidden-profile-marker");
        Files.writeString(storage.resolve("settings.json"), "forbidden-profile-marker");
        Files.writeString(file.resolveSibling("another.jsonl"), "forbidden-profile-marker");
        Files.writeString(workspace.resolve("input.txt"), "forbidden-profile-marker");
        var checkpoint = new AssistantSessionCheckpoint(workspace, agent, "chat");
        byte[] bytes = checkpoint.capture("bridge", "1.1.1", new SessionDedupState());
        assertFalse(new String(bytes, StandardCharsets.UTF_8).contains("forbidden-profile-marker"));
        var next = Files.createDirectory(temp.resolve("second")).toRealPath();
        var restore = new AssistantSessionCheckpoint(next, agent, "chat");
        assertEquals("bridge", restore.restore(bytes, new SessionDedupState()));
        assertEquals(Files.readString(file), Files.readString(transcript(agent, next)));
        try (var files = Files.walk(next)) {
            assertEquals(1, files.filter(Files::isRegularFile).count());
        }
        assertThrows(IOException.class, () -> new AssistantSessionCheckpoint(next, agent, "other")
                .restore(bytes, new SessionDedupState()));
    }

    @Test
    void refusesRedirectedTranscriptAndRestorationDirectory() throws IOException {
        var workspace = Files.createDirectory(temp.resolve("source")).toRealPath();
        var file = transcript("claude", workspace);
        Files.createDirectories(file.getParent());
        var auth = Files.writeString(temp.resolve("auth.json"), "forbidden-profile-marker");
        var checkpoint = new AssistantSessionCheckpoint(workspace, "claude", "chat");
        Files.createSymbolicLink(file, auth);
        assertThrows(IOException.class, () -> checkpoint.capture("", "", new SessionDedupState()));
        Files.delete(file);
        Files.createLink(file, auth);
        if (file.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            assertThrows(IOException.class, () -> checkpoint.capture("", "", new SessionDedupState()));
        }
        Files.delete(file);
        Files.writeString(file, "{\"sessionId\":\"chat\"}\n");
        var bytes = checkpoint.capture("", "", new SessionDedupState());
        var other = Files.createDirectory(temp.resolve("other")).toRealPath();
        Files.createSymbolicLink(other.resolve(".claude-profile"), temp);
        var target = new AssistantSessionCheckpoint(other, "claude", "chat");
        assertThrows(IOException.class, () -> target.restore(bytes, new SessionDedupState()));
        assertFalse(Files.exists(temp.resolve("projects")));
        assertEquals("forbidden-profile-marker", Files.readString(auth));
    }

    private static Path transcript(String agent, Path workspace) {
        var root = workspace.resolve(RunWorkspacePaths.AGENT_STORAGE.get(agent));
        if ("codex".equals(agent)) return root.resolve("sessions/2026/12/30/rollout-2026-12-30T12-00-00-chat.jsonl");
        String cwd = workspace.toString();
        if (java.io.File.separatorChar == '\\' && !"claude".equals(agent)) cwd = cwd.toLowerCase(Locale.ROOT);
        return root.resolve("projects").resolve(cwd.replaceAll("[^a-zA-Z0-9]", "-"))
                .resolve("claude".equals(agent) ? "chat.jsonl" : "chats/chat.jsonl");
    }
}
