package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BenchmarkJudgeWorkspaceTest {
    @TempDir Path root;
    private final ObjectMapper json = new ObjectMapper();

    @org.junit.jupiter.api.BeforeEach
    void canonicalWorkspace() throws IOException {
        root = root.toRealPath();
    }

    @Test
    void linksPointToOriginalWorkspacesAndSurvivePublicationAndRetry() throws Exception {
        Path reference = Files.createDirectories(root.resolve("source run"));
        Path candidate = Files.createDirectories(root.resolve("candidate run"));
        Files.writeString(reference.resolve("result.txt"), "reference result");
        Path staging = evidence(".staging", reference, candidate);

        var inputs = BenchmarkJudgeWorkspace.prepare(staging, json);
        assertEquals("./reference", inputs.reference());
        assertEquals("./candidate", inputs.candidate());
        assertTrue(Files.isSymbolicLink(staging.resolve("judge/reference")));
        Path published = Files.move(staging, root.resolve("published"));
        var retry = BenchmarkJudgeWorkspace.prepare(published, json, (link, target) -> fail("Link already exists"));

        assertEquals(inputs, retry);
        assertEquals("reference result", Files.readString(published.resolve("judge/reference/result.txt")));
        assertFalse(Files.exists(published.resolve("base")));
        assertTrue(retry.prompt(json).contains(reference.toRealPath().toString()));
    }

    @Test
    void deniedUnsupportedOrRestrictedLinksFallBackToAbsolutePaths() throws Exception {
        Path reference = Files.createDirectories(root.resolve("reference"));
        Path candidate = Files.createDirectories(root.resolve("candidate"));
        Path evidence = evidence("evidence", reference, candidate);
        for (Exception failure : new Exception[]{new AccessDeniedException("Windows privilege unavailable"),
                new UnsupportedOperationException("No symlinks"), new SecurityException("Denied")}) {
            var inputs = BenchmarkJudgeWorkspace.prepare(evidence, json, (link, target) -> {
                if (failure instanceof IOException io) throw io;
                throw (RuntimeException) failure;
            });
            assertEquals(reference.toRealPath().toString(), inputs.reference());
            assertEquals(candidate.toRealPath().toString(), inputs.candidate());
            assertFalse(Files.exists(evidence.resolve("judge/reference")));
        }
    }

    @Test
    void eachLinkFallsBackIndependentlyAndDoesNotOverwriteAnExistingFile() throws Exception {
        Path reference = Files.createDirectories(root.resolve("reference"));
        Path candidate = Files.createDirectories(root.resolve("candidate"));
        Path evidence = evidence("evidence", reference, candidate);
        Files.writeString(evidence.resolve("judge/reference"), "keep this file");

        var inputs = BenchmarkJudgeWorkspace.prepare(evidence, json);

        assertEquals(reference.toRealPath().toString(), inputs.reference());
        assertEquals("./candidate", inputs.candidate());
        assertEquals("keep this file", Files.readString(evidence.resolve("judge/reference")));
    }

    @Test
    void supportsLegacyCopiesAndRejectsMissingInputs() throws Exception {
        Path evidence = Files.createDirectories(root.resolve("legacy"));
        Files.createDirectories(evidence.resolve("judge"));
        Files.writeString(evidence.resolve("judge/evidence-manifest.json"), "{}");
        Path reference = Files.createDirectories(evidence.resolve("base"));
        Path candidate = Files.createDirectories(evidence.resolve("challenger"));

        var inputs = BenchmarkJudgeWorkspace.prepare(evidence, json);

        assertEquals(reference.toRealPath(), inputs.referenceRoot());
        assertEquals(candidate.toRealPath(), inputs.candidateRoot());
        Files.delete(candidate);
        assertThrows(IOException.class, () -> BenchmarkJudgeWorkspace.prepare(evidence, json));
    }

    @Test
    void rejectsOverlappingOrRedirectedInputs() throws Exception {
        Path reference = Files.createDirectory(root.resolve("source"));
        Path nested = Files.createDirectory(reference.resolve("nested"));
        Path staging = evidence("stage", reference, nested);
        assertThrows(IOException.class, () -> BenchmarkJudgeWorkspace.prepare(staging, json));
        Files.delete(nested);
        Files.createSymbolicLink(nested, Files.createDirectory(root.resolve("other")));
        assertThrows(IOException.class, () -> BenchmarkJudgeWorkspace.prepare(staging, json));
    }

    private Path evidence(String name, Path reference, Path candidate) throws Exception {
        Path evidence = root.resolve(name);
        Files.createDirectories(evidence.resolve("judge"));
        Files.writeString(evidence.resolve("judge/evidence-manifest.json"), json.writeValueAsString(Map.of(
                "storage_mode", "RUN_WORKSPACES", "source_workspace", reference.toAbsolutePath().toString(),
                "candidate_workspace", candidate.toAbsolutePath().toString())));
        return evidence;
    }
}
