package ru.hgd.sdlc.worker.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort.Point;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort.RepositorySource;
import ru.hgd.sdlc.worker.application.port.out.RunWorkspacePort;
import ru.hgd.sdlc.worker.application.result.FileView;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;

@Component
public class RunWorkspaceAdapter implements RunWorkspacePort {
    private static final String HEADS = "refs/heads/";
    private static final int FILE_LIMIT = 1024 * 1024;

    private final LabVolumeAdapter volume;
    private final LabFixturesAdapter fixtures;
    private final GitCommandsAdapter git;
    private final ExecutionCheckpointPort barriers;
    private final RunEventPort trace;
    private final ObjectMapper json;

    public RunWorkspaceAdapter(LabVolumeAdapter volume, LabFixturesAdapter fixtures, GitCommandsAdapter git,
                               ExecutionCheckpointPort barriers, ObjectMapper json, RunEventPort trace) {
        this.volume = volume;
        this.fixtures = fixtures;
        this.git = git;
        this.barriers = barriers;
        this.trace = trace;
        this.json = json;
    }

    @Override
    public Path path(LabRunEntity run) {
        return volume.root().resolve("workspace").resolve(run.id().toString()).resolve("assign-" + run.assignmentVersion());
    }

    @Override
    public Map<String, String> prepare(LabRunEntity run, List<RepositorySource> sources, CancellationCheck cancellation)
            throws IOException, InterruptedException {
        Path destination = path(run);
        if (sources.isEmpty()) throw new IOException("No repositories for Run");
        Map<String, String> bases = new LinkedHashMap<>();
        byte[] feature = run.feature().getBytes(StandardCharsets.UTF_8);
        String featureDigest = GateSubmissionValidator.digest(feature);
        if (!Files.exists(destination)) {
            Files.createDirectories(destination.getParent());
            Path staging = Files.createTempDirectory(destination.getParent(), ".preparing-");
            try {
                for (var source : sources) {
                    cancellation.check();
                    String alias = source.alias();
                    git.run(staging, "clone", "--no-checkout", fixtures.origin(alias).toString(), alias);
                    Path repo = staging.resolve(alias);
                    if (!source.sourceRef().startsWith(HEADS)) throw new IOException("Expected a branch: " + source.sourceRef());
                    String revision = source.baseSha() != null ? source.baseSha()
                            : "refs/remotes/origin/" + source.sourceRef().substring(HEADS.length());
                    git.run(repo, "checkout", "--no-track", "-b", "run-" + run.id(), revision);
                    bases.put(alias, git.run(repo, "rev-parse", "HEAD"));
                    trace.record(run.id(), "GIT_CHECKOUT_DONE", alias);
                    if (alias.equals(LabFixturesAdapter.ALIASES.getFirst())) {
                        barriers.hit(Point.AFTER_FIRST_CHECKOUT, run.id());
                    }
                }
                Files.write(staging.resolve("feature.txt"), feature);
                Files.writeString(staging.resolve("manifest.json"), json.writeValueAsString(Map.of(
                        "runId", run.id(), "workerId", run.workerId(), "assignmentVersion", run.assignmentVersion(),
                        "bases", bases, "featureDigest", featureDigest)));
                cancellation.check();
                Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                if (Files.exists(staging)) {
                    try (var paths = Files.walk(staging)) {
                        for (Path entry : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(entry);
                    }
                }
            }
        }
        String manifest = Files.readString(destination.resolve("manifest.json"));
        JsonNode stored = json.readTree(manifest);
        if (!run.id().toString().equals(stored.path("runId").asText())
                || !run.workerId().equals(stored.path("workerId").asText())
                || run.assignmentVersion() != stored.path("assignmentVersion").asLong()
                || stored.path("bases").size() != sources.size()
                || !featureDigest.equals(stored.path("featureDigest").asText())
                || !featureDigest.equals(GateSubmissionValidator.digest(Files.readAllBytes(destination.resolve("feature.txt"))))) {
            throw new IOException("Workspace manifest mismatch");
        }
        for (var source : sources) {
            Path repo = destination.resolve(source.alias());
            String actual = git.run(repo, "rev-parse", "HEAD");
            if (!actual.equals(stored.path("bases").path(source.alias()).asText())
                    || (source.baseSha() != null && !actual.equals(source.baseSha()))
                    || !("run-" + run.id()).equals(git.run(repo, "branch", "--show-current"))) {
                throw new IOException("Git checkout mismatch: " + source.alias());
            }
            bases.put(source.alias(), actual);
        }
        return Map.copyOf(bases);
    }

    @Override
    public void writeInput(LabRunEntity run, UUID gateId, byte[] bytes, String digest) throws IOException {
        if (!GateSubmissionValidator.digest(bytes).equals(digest)) throw new IOException("RunScope byte digest mismatch");
        Path root = path(run);
        Path output = root.resolve("requirements.md");
        Path staging = Files.createTempFile(root, ".input-" + gateId, ".tmp");
        try {
            Files.write(staging, bytes);
            Files.move(staging, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staging);
        }
        if (!GateSubmissionValidator.digest(Files.readAllBytes(output)).equals(digest)) {
            throw new IOException("Applied RunScope file digest mismatch");
        }
    }

    @Override
    public FileView read(LabRunEntity run, String relative) throws IOException {
        if (!run.workspaceReady()) throw LabException.missing("Workspace is not ready");
        Path path = Path.of(relative);
        Path root = path(run).toRealPath();
        if (path.isAbsolute() || path.getNameCount() == 0) throw new LabException(400, "Expected a relative file path");
        Path resolved = root;
        for (Path segment : path) {
            String name = segment.toString();
            if (name.equals("..") || name.startsWith(".")) throw new LabException(400, "Invalid file path");
            resolved = resolved.resolve(segment);
            if (Files.isSymbolicLink(resolved)) throw new LabException(400, "Symbolic links are not served");
        }
        if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) throw LabException.missing("File not found");
        try (var file = Files.newInputStream(resolved, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = file.readNBytes(FILE_LIMIT + 1);
            if (bytes.length > FILE_LIMIT) throw new LabException(413, "File too large");
            return new FileView(relative, GateSubmissionValidator.digest(bytes), bytes);
        }
    }
}
