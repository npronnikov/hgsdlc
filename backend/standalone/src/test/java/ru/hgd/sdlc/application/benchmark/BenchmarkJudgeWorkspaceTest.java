package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.UUID;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicket;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxSubreaperProcessLauncher;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.Sandbox;

import static org.junit.jupiter.api.Assertions.*;

class BenchmarkJudgeWorkspaceTest {
    @TempDir Path root;
    private final ObjectMapper json = new ObjectMapper();

    @org.junit.jupiter.api.BeforeEach
    void canonicalWorkspace() throws IOException {
        root = root.toRealPath();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void judgeProbeReceivesBothInputsAsDistinctArguments(boolean links) throws Exception {
        prepareProbe(links);
    }

    private BenchmarkJudgeWorkspace.Inputs prepareProbe(boolean links) throws Exception {
        var reference = Files.createDirectory(root.resolve("source run"));
        var candidate = Files.createDirectory(root.resolve("candidate run"));
        var stage = evidence("stage", reference, candidate);
        var inputs = links ? BenchmarkJudgeWorkspace.prepare(stage, json)
                : BenchmarkJudgeWorkspace.prepare(stage, json, (link, target) -> { throw new IOException("denied"); });
        assertEquals(!links, Path.of(inputs.reference()).isAbsolute());
        assertEquals(!links, Path.of(inputs.candidate()).isAbsolute());
        assertEquals(java.util.List.of(reference, candidate), inputs.readOnlyRoots());
        var judge = stage.resolve("judge");
        for (var input : inputs.readOnlyRoots()) Files.writeString(input.resolve("probe"), "original");
        assertEquals(reference, judge.resolve(inputs.reference()).toRealPath());
        assertEquals(candidate, judge.resolve(inputs.candidate()).toRealPath());
        return inputs;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "HGSDLC_TEST_SUPERVISOR_BINARY", matches = ".+")
    void nativeJudgeReadsBothRootsAndWritesOnlyItsOwnTree(boolean links) throws Exception {
        var inputs = prepareProbe(links);
        var judge = root.resolve("stage/judge");
        var state = Files.createDirectory(root.resolve("state"));
        var ticket = new LaunchTicket(UUID.randomUUID(), "test-worker", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), judge, null, root.resolve("stderr.txt"));
        var tickets = new LaunchTicketStore(root.resolve("tickets"), ticket.instanceId(), ticket.workerId(), json);
        tickets.persist(ticket);
        var control = Files.createTempDirectory(Path.of("/tmp"), "hg-test-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        try {
            var launcher = LinuxSubreaperProcessLauncher.open(Path.of(System.getenv("HGSDLC_TEST_SUPERVISOR_BINARY")),
                    control, tickets, json, ignored -> {}, true);
            var command = List.of("/bin/sh", "-c", """
                    set -eu
                    test "$#" -eq 2 || exit 50
                    for input in "$@"; do
                      test -r "$input/probe" || exit 51
                      if (printf changed > "$input/probe") 2>/dev/null; then exit 52; fi
                    done
                    printf '{}\\n' > sandbox-probe.json
                    """, "judge", inputs.reference(), inputs.candidate());
            var request = new ProcessExecutionRequest(ticket.runId(), command, judge, Map.of(),
                    0, null, ticket.stderrPath(), false).withSandbox(
                    Sandbox.agent(judge, state, inputs.readOnlyRoots(), false));
            var process = launcher.spawn(ticket, request);
            try {
                assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(0, process.exitValue());
                assertEquals("{}\n", Files.readString(judge.resolve("sandbox-probe.json")));
                for (var input : inputs.readOnlyRoots()) {
                    assertEquals("original", Files.readString(input.resolve("probe")));
                }
            } finally {
                assertTrue(launcher.stopAndConfirm(ticket, java.time.Duration.ofSeconds(5)).groupExited());
            }
        } finally {
            Files.delete(control);
        }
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
