package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreviousWriterFenceTest {
    private static final String WORKER = "worker-0";
    private final UUID volume = UUID.randomUUID();
    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir
    Path temporary;
    private Path workspace;
    private Path journal;

    @BeforeEach
    void useCanonicalWorkspace() throws IOException {
        workspace = Files.createDirectory(temporary.toRealPath().resolve("workspace"));
        Files.writeString(workspace.resolve(".hgsdlc-volume-id"), volume.toString());
        journal = workspace.resolve("generations");
    }

    @Test
    void freshJournalRetainsExplicitPredecessors() throws IOException {
        var fence = fence();
        assertFalse(fence.hasRecordedGenerations());
        UUID predecessor = UUID.randomUUID();
        assertTrue(fence.unresolvedGenerations().isEmpty());
        assertEquals(Set.of(predecessor), fence.unresolvedGenerations(Set.of(predecessor)));
    }

    @Test
    void failedRecoveryDoesNotForgetAnyActiveGeneration() throws IOException {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var fence = fence();
        fence.recordActive(first);
        fence.recordActive(second);
        fence.recordActive(first);

        var restarted = fence();
        assertTrue(restarted.hasRecordedGenerations());
        assertEquals(Set.of(first, second), restarted.unresolvedGenerations());
        assertEquals(Set.of(first, second), restarted.unresolvedGenerations(Set.of(second)));
        assertEquals(Set.of(first, second), fence().unresolvedGenerations());
    }

    @Test
    void cleanGenerationStaysCleanAcrossRepeatedPublicationAndReopen() throws IOException {
        UUID incarnation = UUID.randomUUID();
        var fence = fence();
        fence.recordActive(incarnation);
        fence.recordClean(incarnation);
        fence.recordActive(incarnation);
        fence.recordClean(incarnation);

        var restarted = fence();
        assertTrue(restarted.hasRecordedGenerations());
        assertTrue(restarted.unresolvedGenerations().isEmpty());
        assertTrue(restarted.unresolvedGenerations(Set.of(incarnation)).isEmpty());
    }

    @Test
    void anUnrecordedPredecessorCannotBeMarkedClean() throws IOException {
        UUID predecessor = UUID.randomUUID();
        var fence = fence();
        assertThrows(IOException.class, () -> fence.recordClean(predecessor));
        assertFalse(fence.hasRecordedGenerations());
    }

    @Test
    void invalidJournalRecordsFailClosed() throws IOException {
        UUID predecessor = UUID.randomUUID();
        var fence = fence();
        fence.recordActive(predecessor);
        var marker = journal.resolve(predecessor + ".json");
        String valid = Files.readString(marker);
        for (String invalid : Set.of("{", "{\"version\":2," + valid.substring(1), valid + " ".repeat(4096))) {
            Files.writeString(marker, invalid);
            assertThrows(IOException.class, fence::unresolvedGenerations);
        }
    }

    @Test
    void journalRecordsCannotBeFollowedThroughSymlinksOrBorrowedByAnotherVolume() throws IOException {
        UUID incarnation = UUID.randomUUID();
        var fence = fence();
        fence.recordActive(incarnation);

        var wrongVolume = new PreviousWriterFence(journal, UUID.randomUUID(), WORKER, mapper);
        assertThrows(IOException.class, wrongVolume::unresolvedGenerations);

        var marker = journal.resolve(incarnation + ".json");
        var saved = Files.move(marker, workspace.getParent().resolve("saved.json"));
        Files.createSymbolicLink(marker, saved);
        assertThrows(IOException.class, fence::unresolvedGenerations);
        assertThrows(IOException.class, () -> fence.recordClean(incarnation));
        assertTrue(Files.isSymbolicLink(marker));
    }

    private PreviousWriterFence fence() throws IOException {
        return new PreviousWriterFence(journal, volume, WORKER, mapper);
    }
}
