package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Resolves both new workspace references and previously collected evidence copies. */
final class BenchmarkJudgeWorkspace {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkJudgeWorkspace.class);

    private BenchmarkJudgeWorkspace() {}

    record Inputs(String reference, String candidate, Path referenceRoot, Path candidateRoot) {
        List<Path> readOnlyRoots() {
            return List.of(referenceRoot, candidateRoot);
        }

        String prompt(ObjectMapper json) throws IOException {
            return "Evidence locations (authoritative; replace any legacy ../base and ../challenger paths in the instructions):\n"
                    + json.writeValueAsString(Map.of(
                            "reference", reference, "candidate", candidate,
                            "reference_absolute_path", referenceRoot.toString(),
                            "candidate_absolute_path", candidateRoot.toString()))
                    + "\nUse the local links when available; if a tool cannot follow a link, use its absolute path. "
                    + "Both inputs are read-only: do not edit files or run commands that modify these workspaces. "
                    + "Write all judge output only in the judge directory.\n\n";
        }
    }

    @FunctionalInterface
    interface LinkCreator {
        void create(Path link, Path target) throws IOException;
    }

    static Inputs prepare(Path evidenceRoot, ObjectMapper json) throws IOException {
        return prepare(evidenceRoot, json, Files::createSymbolicLink);
    }

    static Inputs prepare(Path evidenceRoot, ObjectMapper json, LinkCreator links) throws IOException {
        Path root = evidenceRoot.toAbsolutePath().normalize();
        Path judge = root.resolve("judge");
        JsonNode manifest = json.readTree(Files.readString(judge.resolve("evidence-manifest.json")));
        boolean workspaceReferences = "RUN_WORKSPACES".equals(manifest.path("storage_mode").asText());
        Path reference = workspaceReferences ? workspace(manifest, "source_workspace") : root.resolve("base");
        Path candidate = workspaceReferences ? workspace(manifest, "candidate_workspace") : root.resolve("challenger");
        if (!Files.isDirectory(reference) || !Files.isDirectory(candidate)) {
            throw new IOException("Reference or candidate workspace is unavailable");
        }
        validate(judge, reference, candidate);
        return new Inputs(linkOrPath(judge, "reference", reference, links),
                linkOrPath(judge, "candidate", candidate, links), reference, candidate);
    }

    static void validate(Path judge, Path reference, Path candidate) throws IOException {
        requireDirectory(judge);
        requireDirectory(reference);
        requireDirectory(candidate);
        if (judge.startsWith(reference) || reference.startsWith(judge)
                || judge.startsWith(candidate) || candidate.startsWith(judge)
                || reference.startsWith(candidate) || candidate.startsWith(reference)) {
            throw new IOException("Judge workspace and both inputs must be disjoint");
        }
    }

    static Path caseRoot(String workerRoot, UUID benchmarkId, int ordinal, String storedRoot) throws IOException {
        Path expected = Path.of(workerRoot).toAbsolutePath().normalize()
                .resolve("benchmark-evidence").resolve(benchmarkId.toString()).resolve("case-" + ordinal);
        if (!expected.toString().equals(storedRoot)) {
            throw new IOException("Evidence directory does not match the benchmark case owner");
        }
        return expected;
    }

    static void requireDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("Missing or redirected Judge directory: " + path.getFileName());
        }
    }

    static void requireFile(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("Missing or redirected Judge file: " + path.getFileName());
        }
    }

    static Inputs prepareOwned(Path judge, Path reference, Path candidate) {
        return new Inputs(linkOrPath(judge, "reference", reference, Files::createSymbolicLink),
                linkOrPath(judge, "candidate", candidate, Files::createSymbolicLink), reference, candidate);
    }

    private static Path workspace(JsonNode manifest, String field) throws IOException {
        String value = manifest.path(field).asText("");
        if (value.isBlank() || !Path.of(value).isAbsolute()) {
            throw new IOException("Missing absolute workspace path: " + field);
        }
        return Path.of(value).normalize();
    }

    private static String linkOrPath(Path judge, String name, Path target, LinkCreator links) {
        Path link = judge.resolve(name);
        try {
            if (Files.isSymbolicLink(link)) {
                if (Files.isDirectory(link) && Files.isSameFile(link, target)) return "./" + name;
                Files.delete(link);
            }
            links.create(link, target);
            return "./" + name;
        } catch (IOException | UnsupportedOperationException | SecurityException ex) {
            log.info("benchmark_judge_link_unavailable link={} target={} reason={}", link, target, ex.toString());
            return target.toString();
        }
    }
}
