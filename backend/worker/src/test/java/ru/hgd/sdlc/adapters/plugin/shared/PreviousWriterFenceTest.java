package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreviousWriterFenceTest {
    private static final String WORKER = "worker-0";
    private final UUID volume = UUID.randomUUID();
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<UUID, byte[]> proofs = new HashMap<>();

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
    void freshJournalAllowsOnlyAnUnclaimedWorkspace() throws IOException {
        var fence = fence();
        assertFalse(fence.hasRecordedGenerations());
        assertTrue(fence.allowsRecovery(Set.of()));
        assertFalse(fence.allowsRecovery(Set.of(UUID.randomUUID())));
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
        proofs.put(second, proof(second, WORKER, volume, "CONTAINER_TERMINATED"));
        assertFalse(restarted.allowsRecovery(Set.of(second)));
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
        assertTrue(restarted.allowsRecovery(Set.of(incarnation)));
    }

    @Test
    void externalProofMustBindEveryPredecessorToTheExactWorkerAndVolume() throws IOException {
        UUID active = UUID.randomUUID();
        UUID legacy = UUID.randomUUID();
        var fence = fence();
        fence.recordActive(active);
        proofs.put(active, proof(active, WORKER, volume, "CONTAINER_TERMINATED"));
        proofs.put(legacy, proof(legacy, "worker-neighbor", volume, "STORAGE_FENCED"));
        assertFalse(fence.allowsRecovery(Set.of(legacy)));
        proofs.put(legacy, proof(legacy, WORKER, UUID.randomUUID(), "STORAGE_FENCED"));
        assertFalse(fence.allowsRecovery(Set.of(legacy)));
        proofs.put(legacy, proof(active, WORKER, volume, "STORAGE_FENCED"));
        assertFalse(fence.allowsRecovery(Set.of(legacy)));
        proofs.put(legacy, proof(legacy, WORKER, volume, "STORAGE_FENCED"));
        assertTrue(fence.allowsRecovery(Set.of(legacy)));
    }

    @Test
    void unsupportedMalformedDuplicateAndOversizedProofsFailClosed() throws IOException {
        var fence = fence();
        UUID predecessor = UUID.randomUUID();
        proofs.put(predecessor, proof(predecessor, WORKER, volume, "POD_DELETED"));
        assertFalse(fence.allowsRecovery(Set.of(predecessor)));
        proofs.put(predecessor, "{".getBytes(UTF_8));
        assertFalse(fence.allowsRecovery(Set.of(predecessor)));
        byte[] validProof = proof(predecessor, WORKER, volume, "CONTAINER_TERMINATED");
        proofs.put(predecessor, ("{\"version\":2," + new String(validProof, UTF_8).substring(1)).getBytes(UTF_8));
        assertFalse(fence.allowsRecovery(Set.of(predecessor)));
        proofs.put(predecessor, (new String(validProof, UTF_8) + " ".repeat(4096)).getBytes(UTF_8));
        assertFalse(fence.allowsRecovery(Set.of(predecessor)));
    }

    @Test
    void unreadableProofAndWritableProofDirectoryCannotAuthorizeARecovery() throws IOException {
        UUID predecessor = UUID.randomUUID();
        var unreadable = new PreviousWriterFence(incarnation -> {
            throw new IOException("source unreachable");
        }, journal, volume, WORKER, mapper);
        assertFalse(unreadable.allowsRecovery(Set.of(predecessor)));

        Path writable = Files.createDirectory(workspace.getParent().resolve("proofs"));
        Files.write(writable.resolve(predecessor + ".json"),
                proof(predecessor, WORKER, volume, "CONTAINER_TERMINATED"));
        var untrusted = new PreviousWriterFence(journal, volume, WORKER, mapper, writable);
        assertFalse(untrusted.allowsRecovery(Set.of(predecessor)));
    }

    @Test
    void proofDirectoryWithinTheWritableWorkspaceCannotBeConfigured() throws IOException {
        Path nested = Files.createDirectory(workspace.resolve("nested-proofs"));
        assertThrows(IOException.class, () -> new PreviousWriterFence(journal, volume, WORKER, mapper, nested));
    }

    @Test
    void recordingARecoveredLegacyGenerationRequiresProofAndRemembersItAfterRemoval() throws IOException {
        UUID legacy = UUID.randomUUID();
        var fence = fence();
        assertThrows(IOException.class, () -> fence.recordClean(legacy));
        assertFalse(fence.hasRecordedGenerations());

        proofs.put(legacy, proof(legacy, WORKER, volume, "STORAGE_FENCED"));
        assertTrue(fence.allowsRecovery(Set.of(legacy)));
        fence.recordClean(legacy);
        proofs.clear();
        assertTrue(fence().allowsRecovery(Set.of(legacy)));
    }

    @Test
    void journalRecordsCannotBeFollowedThroughSymlinksOrBorrowedByAnotherVolume() throws IOException {
        UUID incarnation = UUID.randomUUID();
        var fence = fence();
        fence.recordActive(incarnation);

        var wrongVolume = new PreviousWriterFence(journal, UUID.randomUUID(), WORKER, mapper, null);
        assertThrows(IOException.class, () -> wrongVolume.allowsRecovery(Set.of()));

        var marker = journal.resolve(incarnation + ".json");
        var saved = Files.move(marker, workspace.getParent().resolve("saved.json"));
        Files.createSymbolicLink(marker, saved);
        assertThrows(IOException.class, fence::unresolvedGenerations);
        assertThrows(IOException.class, () -> fence.recordClean(incarnation));
        assertTrue(Files.isSymbolicLink(marker));
    }

    @Test
    void exactMountOptionsRejectWritableProofFileOverlay() {
        String[] mounts = {
            "10 1 0:1 / / rw - overlay overlay rw",
            "11 10 0:1 /trusted /proof\\040mount ro,nodev - overlay overlay rw",
            "12 11 0:1 /untrusted /proof\\040mount/writable.json rw,nodev - overlay overlay rw",
            "13 11 0:1 /untrusted /proof\\040mount/stacked.json rw - overlay overlay rw",
            "14 13 0:1 /trusted /proof\\040mount/stacked.json ro - overlay overlay rw"
        };
        assertTrue(PreviousWriterFence.onReadOnlyMount(Path.of("/proof mount"), mounts));
        assertTrue(PreviousWriterFence.onReadOnlyMount(Path.of("/proof mount/trusted.json"), mounts));
        assertFalse(PreviousWriterFence.onReadOnlyMount(Path.of("/proof mount/writable.json"), mounts));
        assertFalse(PreviousWriterFence.onReadOnlyMount(Path.of("/proof mount/stacked.json"), mounts));
    }

    private PreviousWriterFence fence() throws IOException {
        return new PreviousWriterFence(proofs::get, journal, volume, WORKER, mapper);
    }

    private byte[] proof(UUID incarnation, String worker, UUID expectedVolume, String kind) throws IOException {
        return mapper.createObjectNode().put("version", 1).put("workerId", worker)
                .put("volumeId", expectedVolume.toString()).put("incarnationId", incarnation.toString())
                .put("kind", kind).toString().getBytes(UTF_8);
    }
}
