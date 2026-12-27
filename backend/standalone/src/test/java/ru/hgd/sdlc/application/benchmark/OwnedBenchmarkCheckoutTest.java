package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceRunsService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceOwnerAccess;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OwnedBenchmarkCheckoutTest {
    private static final List<String> ALIASES = List.of("api", "web");
    private static final UUID PROJECT = UUID.randomUUID();

    @TempDir Path temp;

    private final ObjectMapper json = new ObjectMapper();
    private final Identity owner = new Identity("owned-worker", UUID.randomUUID());
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final Map<String, String> bases = new HashMap<>();
    private final AtomicBoolean expireAfterFetch = new AtomicBoolean();
    private final AtomicBoolean expired = new AtomicBoolean();
    private Path sourceRoot;
    private Path candidateRoot;
    private RunEntity source;
    private RunEntity candidate;
    private BenchmarkBasketService baskets;
    private final List<RunRepositoryEntity> repositories = new ArrayList<>();
    private OwnedBenchmarkCheckout checkout;
    private String frozen;

    @BeforeEach
    void prepareOwnerAndFrozenSource() throws Exception {
        Path workspace = Files.createDirectory(temp.toRealPath().resolve("owner"));
        UUID sourceId = UUID.randomUUID();
        sourceRoot = workspace.resolve("runs").resolve(sourceId.toString());
        source = RunEntity.builder().id(sourceId).projectId(PROJECT).status(RunStatus.COMPLETED)
                .workspaceRoot(sourceRoot.toString()).flowSnapshotJson("{}").build();
        UUID candidateId = UUID.randomUUID();
        candidateRoot = workspace.resolve("runs").resolve(candidateId.toString());
        candidate = RunEntity.builder().id(candidateId).projectId(PROJECT).status(RunStatus.CREATED)
                .workspaceRoot(candidateRoot.toString()).launchSource(RunLaunchSource.BENCHMARK)
                .benchmarkProtected(true).workBranch("benchmark/" + UUID.randomUUID()).build();

        var runRepositories = mock(RunRepositoryRepository.class);
        Files.createDirectories(sourceRoot.resolve(".hgsdlc"));
        Files.writeString(sourceRoot.resolve(".hgsdlc/evidence"), "source only");
        for (String alias : ALIASES) {
            Path repo = Files.createDirectory(sourceRoot.resolve(alias));
            git(repo, "init");
            git(repo, "config", "user.email", "benchmark-checkout@example.invalid");
            git(repo, "config", "user.name", "Benchmark Checkout");
            Path file = repo.resolve("readme.txt");
            Files.writeString(file, alias + " base");
            git(repo, "add", "readme.txt");
            git(repo, "commit", "-m", "base");
            String base = git(repo, "rev-parse", "HEAD");
            bases.put(alias, base);
            Files.writeString(file, alias + " completed");
            git(repo, "commit", "-am", "complete");
            Files.writeString(file, alias + " uncommitted");
            repositories.add(RunRepositoryEntity.builder().runId(sourceId).alias(alias).baseHeadSha(base).build());
        }
        when(runRepositories.findByRunIdOrderBySelectionOrderAscAliasAsc(sourceId)).thenReturn(repositories);
        when(queue.findOwner(sourceId)).thenReturn(Optional.of(owner.workerId()));
        when(queue.findOwner(candidateId)).thenReturn(Optional.of(owner.workerId()));

        var registry = mock(WorkerRegistryRepository.class);
        var registration = new Registration(owner, URI.create("http://localhost:5348"),
                workspace.toString(), "profile", 1);
        when(registry.findByWorkerId(owner.workerId()))
                .thenReturn(Optional.of(new Entry(registration, State.READY, Instant.now(), 1, false, null)));
        var local = mock(WorkerRegistrationSession.class);
        when(local.acceptsWork()).thenReturn(true);
        when(local.identity()).thenReturn(owner);
        var runs = mock(ExecutionRunRepository.class);
        when(runs.findById(sourceId)).thenReturn(Optional.of(source));
        var processes = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runs));
        var paths = new RunWorkspacePaths(null, null);
        var ownership = new BenchmarkCaseOwnershipAdapter(new BenchmarkSourceOwnerAccess(registry, queue));
        var workspaceAccess = new BenchmarkSourceWorkspace(ownership, local, paths, request -> {
                    assertThat(request.sandbox().workspace()).isEqualTo(request.workingDirectory());
                    if (request.command().contains("fetch")) {
                        assertThat(request.command()).doesNotContain(sourceRoot.resolve("api").toString(),
                                sourceRoot.resolve("web").toString());
                    }
                    var result = processes.execute(request);
                    if (request.command().contains("fetch") && expireAfterFetch.get()) {
                        assertThat(request.runId()).isEqualTo(candidateId);
                        expired.set(true);
                    }
                    return result;
                });
        baskets = new BenchmarkBasketService(mock(JdbcTemplate.class), new BenchmarkSourceRunsService(runs, runRepositories), json, ownership);
        var sourceReader = new BenchmarkSourceInspector(new BenchmarkSourceRunsService(runs, runRepositories),
                mock(BenchmarkSourceAccess.class), workspaceAccess);
        baskets.setLocalSourceReader(sourceReader);
        var health = baskets.health(sourceId, ALIASES);
        assertThat(health.status()).as(health.reason()).isEqualTo("HEALTHY");
        frozen = json.writeValueAsString(health.manifest());
        checkout = new OwnedBenchmarkCheckout(ownership, workspaceAccess, sourceReader, json);
    }

    @Test
    void preparesEachAliasAtItsOwnFrozenBaseWithIndependentGitObjects() throws Exception {
        assertThat(prepare()).containsExactlyInAnyOrderEntriesOf(bases);
        for (var entry : bases.entrySet()) {
            String alias = entry.getKey();
            String base = entry.getValue();
            Path repo = candidateRoot.resolve(alias);
            assertThat(git(repo, "rev-parse", "HEAD")).isEqualTo(base);
            assertThat(git(repo, "rev-parse", "refs/hgsdlc/launch-base")).isEqualTo(base);
            assertThat(git(repo, "symbolic-ref", "--short", "HEAD")).isEqualTo(candidate.getWorkBranch());
            assertThat(Files.readString(repo.resolve("readme.txt"))).isEqualTo(alias + " base");
            assertThat(git(repo, "remote")).isEmpty();
            String sourceHead = git(sourceRoot.resolve(alias), "rev-parse", "HEAD");
            assertThat(git(repo, "cat-file", "--batch-all-objects", "--batch-check=%(objectname)"))
                    .doesNotContain(sourceHead);
            Path object = Path.of(".git/objects", base.substring(0, 2), base.substring(2));
            if (Files.exists(repo.resolve(object))) {
                assertThat(Files.isSameFile(repo.resolve(object), sourceRoot.resolve(alias).resolve(object))).isFalse();
            } else {
                // A bundle can be retained as a pack even when the source has loose objects.
                assertThat(repo.resolve(".git/objects/pack")).isDirectoryContaining("glob:**.pack");
            }
            assertThat(repo.resolve(".git/base.bundle")).doesNotExist();
            git(repo, "fsck", "--full", "--no-dangling");
            assertThat(repo.resolve(".git/objects/info/alternates")).doesNotExist();
            assertThat(repo.resolve(".git/info/exclude")).isRegularFile();
        }
        assertThat(candidateRoot.resolve(".hgsdlc/evidence")).doesNotExist();
        assertThat(Files.readString(sourceRoot.resolve("api/readme.txt"))).isEqualTo("api uncommitted");
    }

    @Test
    void acceptsSelfContainedLocalBaseWithoutRemoteBranchAndDetectsArtifactChanges() throws Exception {
        var healthy = baskets.health(source.getId(), ALIASES);
        assertThat(healthy.status()).as(healthy.reason()).isEqualTo("HEALTHY");
        var original = json.valueToTree(healthy.manifest());
        for (String alias : ALIASES) {
            assertThat(git(sourceRoot.resolve(alias), "remote")).isEmpty();
            assertThat(original.path("repositories").path(alias).path("base_sha").asText()).isEqualTo(bases.get(alias));
        }

        Files.writeString(sourceRoot.resolve(".hgsdlc/evidence"), "tampered source artifact");
        var changed = baskets.health(source.getId(), ALIASES);
        assertThat(changed.status()).as(changed.reason()).isEqualTo("HEALTHY");
        assertThat(changed.manifest()).isNotEqualTo(healthy.manifest());
        var changedManifest = json.valueToTree(changed.manifest());
        assertThat(changedManifest.path("runtime_artifacts_sha256")).isNotEqualTo(original.path("runtime_artifacts_sha256"));
        assertThat(changedManifest.path("repositories")).isEqualTo(original.path("repositories"));

        repositories.stream().filter(binding -> "api".equals(binding.getAlias())).findFirst().orElseThrow()
                .setBaseHeadSha("0123456789012345678901234567890123456789");
        assertThat(baskets.health(source.getId(), ALIASES).status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void retriesTheSameCandidateWhenAClaimExpiresAfterFetch() throws Exception {
        expireAfterFetch.set(true);
        assertThatThrownBy(this::prepare).isInstanceOf(IllegalStateException.class).hasMessage("Claim expired");
        assertThat(candidateRoot.resolve("api")).doesNotExist();
        assertThat(candidateRoot.resolve("web")).doesNotExist();
        expireAfterFetch.set(false);
        expired.set(false);
        assertThat(prepare()).containsExactlyInAnyOrderEntriesOf(bases);
        Files.writeString(candidateRoot.resolve("api/.git/retry-marker"), "reused");
        assertThat(prepare()).containsExactlyInAnyOrderEntriesOf(bases);
        assertThat(candidateRoot.resolve("api/.git/retry-marker")).hasContent("reused");
    }

    @Test
    void rejectsCandidateAssignedToAnotherWorkerBeforeWriting() {
        when(queue.findOwner(candidate.getId())).thenReturn(Optional.of("different-worker"));

        assertThatThrownBy(this::prepare).isInstanceOf(RunWorkerUnavailableException.class);
        assertThat(candidateRoot).doesNotExist();
    }

    @Test
    void rejectsCandidateWorkspaceOutsideRegisteredRootBeforeWriting() {
        Path other = temp.resolve(candidate.getId().toString());
        candidate.setWorkspaceRoot(other.toString());

        assertThatThrownBy(this::prepare).isInstanceOf(IOException.class).hasMessageContaining("registered worker");
        assertThat(other).doesNotExist();
        assertThat(candidateRoot).doesNotExist();
    }

    @Test
    void rejectsChangedSourceManifestBeforeWriting() throws Exception {
        Files.writeString(sourceRoot.resolve("api/readme.txt"), "changed");
        assertThatThrownBy(this::prepare).isInstanceOf(IOException.class).hasMessageContaining("contents changed");
        assertThat(candidateRoot).doesNotExist();
    }

    @Test
    void missingFrozenBaseCannotBePublishedIntoTheCandidate() throws Exception {
        String base = bases.get("api");
        Path object = sourceRoot.resolve("api/.git/objects").resolve(base.substring(0, 2)).resolve(base.substring(2));
        Files.delete(object);

        assertThatThrownBy(this::prepare).isInstanceOf(IOException.class);
        assertThat(candidateRoot).doesNotExist();
    }

    @Test
    void rejectsRedirectedCandidateAliasWithoutChangingSource() throws Exception {
        Files.createDirectory(candidateRoot);
        Files.createSymbolicLink(candidateRoot.resolve("api"), sourceRoot.resolve("api"));
        String sourceHead = git(sourceRoot.resolve("api"), "rev-parse", "HEAD");

        assertThatThrownBy(this::prepare).isInstanceOf(IOException.class).hasMessageContaining("redirected");
        assertThat(git(sourceRoot.resolve("api"), "rev-parse", "HEAD")).isEqualTo(sourceHead);
        assertThat(candidateRoot.resolve("web")).doesNotExist();
    }

    @Test
    void rejectsDirtyExistingCandidateAtTheCorrectBase() throws Exception {
        prepare();
        Path readme = candidateRoot.resolve("api/readme.txt");
        Files.writeString(readme, "unexpected edits");
        assertThatThrownBy(this::prepare).isInstanceOf(IOException.class).hasMessageContaining("Candidate worktree");
        assertThat(readme).hasContent("unexpected edits");
    }

    private Map<String, String> prepare() throws IOException {
        return checkout.prepare(owner, BenchmarkSourceFixtures.snapshot(source), BenchmarkSourceFixtures.snapshot(candidate), frozen, ALIASES, () -> {
            if (expired.get()) {
                throw new IllegalStateException("Claim expired");
            }
        });
    }

    private static String git(Path repo, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-C", repo.toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
        return output.strip();
    }
}
