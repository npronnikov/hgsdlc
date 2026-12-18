package ru.hgd.sdlc.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceHealth;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceInspector;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceRunsService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkBasketHealthTest {
    @TempDir Path root;

    @Test
    void comparesManifestContentsAcrossDifferentJsonKeyOrders() {
        BenchmarkBasketService service = new BenchmarkBasketService(mock(JdbcTemplate.class), null, new ObjectMapper());
        var health = new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null,
                Map.of("repositories", Map.of("api", Map.of("base_sha", "base", "head_sha", "head")),
                        "source_run_uuid", "source"));

        assertNull(service.manifestChangeReason("""
                {"source_run_uuid":"source","repositories":{"api":{"head_sha":"head","base_sha":"base"}}}
                """, health));
        assertEquals("Source Run workspace contents changed since the manifest was saved",
                service.manifestChangeReason("""
                        {"source_run_uuid":"source","repositories":{"api":{"head_sha":"different","base_sha":"base"}}}
                        """, health));
        assertEquals("Stored Source Run manifest is invalid", service.manifestChangeReason("{", health));
        assertEquals("Source Run .hgsdlc directory is missing", service.manifestChangeReason("{}",
                new BenchmarkSourceHealth(Instant.now(), "UNAVAILABLE",
                        "Source Run .hgsdlc directory is missing", Map.of())));
    }

    @Test
    void acceptsSelfContainedLocalBaseWithoutRemoteBranchAndDetectsArtifactChanges() throws Exception {
        Path repository = root.resolve("api");
        Files.createDirectories(repository);
        git(repository, "init");
        git(repository, "config", "user.email", "benchmark@example.invalid");
        git(repository, "config", "user.name", "Benchmark Test");
        Files.writeString(repository.resolve("README.md"), "base\n");
        git(repository, "add", "README.md");
        git(repository, "commit", "-m", "base");
        String base = git(repository, "rev-parse", "HEAD");
        Files.writeString(repository.resolve("README.md"), "completed\n");
        git(repository, "commit", "-am", "completed");
        Files.createDirectories(root.resolve(".hgsdlc/context"));
        Files.writeString(root.resolve(".hgsdlc/context/request.txt"), "feature\n");

        UUID id = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(id).status(RunStatus.COMPLETED)
                .flowSnapshotJson("{}").workspaceRoot(root.toString()).build();
        RunRepositoryEntity binding = RunRepositoryEntity.builder().runId(id).alias("api")
                .baseHeadSha(base).build();
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        RunRepositoryRepository bindings = mock(RunRepositoryRepository.class);
        RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
        when(runs.findById(id)).thenReturn(Optional.of(run));
        when(bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(id)).thenReturn(List.of(binding));
        when(paths.resolveRunRoot(run.getWorkspaceRoot(), id)).thenReturn(root);
        BenchmarkBasketService service = new BenchmarkBasketService(mock(JdbcTemplate.class),
                new BenchmarkSourceRunsService(runs, bindings), new ObjectMapper());
        ReflectionTestUtils.invokeMethod(service, "setLocalSourceReader",
                new BenchmarkSourceInspector(new BenchmarkSourceRunsService(runs, bindings), paths, null, null));

        var healthy = service.health(id, List.of("api"));
        assertEquals("HEALTHY", healthy.status());
        assertEquals(base, ((java.util.Map<?, ?>) ((java.util.Map<?, ?>) healthy.manifest()
                .get("repositories")).get("api")).get("base_sha"));

        Files.writeString(root.resolve(".hgsdlc/context/request.txt"), "tampered\n");
        var changed = service.health(id, List.of("api"));
        assertEquals("HEALTHY", changed.status());
        assertNotEquals(healthy.manifest(), changed.manifest());

        binding.setBaseHeadSha("0123456789012345678901234567890123456789");
        assertEquals("UNAVAILABLE", service.health(id, List.of("api")).status());
    }

    private static String git(Path repo, String... args) throws Exception {
        java.util.ArrayList<String> command = new java.util.ArrayList<>(List.of("git", "-C", repo.toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        if (process.waitFor() != 0) throw new AssertionError(output);
        return output.trim();
    }
}
