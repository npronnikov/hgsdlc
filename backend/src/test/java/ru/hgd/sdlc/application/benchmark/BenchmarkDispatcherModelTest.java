package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BenchmarkDispatcherModelTest {
    @TempDir Path root;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "candidate-model")
    void dispatchUsesFrozenCandidateModelAndSupportsLegacyConfig(String model) throws Exception {
        Path sourceRoot = Files.createDirectories(root.resolve("source"));
        Path repo = Files.createDirectories(sourceRoot.resolve("code"));
        git(repo, "init");
        Files.writeString(repo.resolve("source.txt"), "source");
        git(repo, "add", ".");
        git(repo, "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-m", "initial");
        String base = git(repo, "rev-parse", "HEAD");
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:benchmark-dispatch-model-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("""
                CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, project_id UUID, challenger_flow VARCHAR,
                    gate_mode VARCHAR, config_json CLOB, status VARCHAR, started_at TIMESTAMP WITH TIME ZONE,
                    finished_at TIMESTAMP WITH TIME ZONE, resource_version BIGINT DEFAULT 0)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID, ordinal INT,
                    source_run_id UUID, candidate_run_id UUID, candidate_run_uuid UUID, source_manifest_json CLOB,
                    feature_request CLOB, status VARCHAR, candidate_status VARCHAR, dispatch_token UUID,
                    dispatch_lease_until TIMESTAMP WITH TIME ZONE, started_at TIMESTAMP WITH TIME ZONE,
                    finished_at TIMESTAMP WITH TIME ZONE, error_code VARCHAR, error_message CLOB,
                    resource_version BIGINT DEFAULT 0)
                """);
        jdbc.execute("CREATE TABLE runs(id UUID, work_branch VARCHAR, launch_source VARCHAR)");
        UUID benchmarkId = UUID.randomUUID(), caseId = UUID.randomUUID(), sourceId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID(), projectId = UUID.randomUUID();
        ObjectMapper json = new ObjectMapper();
        var config = json.createObjectNode();
        config.putArray("repository_aliases").add("code");
        if (model != null) config.put("run_model", model);
        String manifest = json.writeValueAsString(Map.of("repositories", Map.of("code", Map.of("base_sha", base))));
        jdbc.update("INSERT INTO benchmark_runs(id,project_id,challenger_flow,gate_mode,config_json,status) VALUES(?,?,?,?,?,?)",
                benchmarkId, projectId, "challenger@1", "MANUAL", config.toString(), "RUNNING");
        jdbc.update("INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_id,source_manifest_json,feature_request,status) VALUES(?,?,?,?,?,?,?)",
                caseId, benchmarkId, 1, sourceId, manifest, "Feature", "PENDING");
        var source = RunEntity.builder().id(sourceId).targetBranch("main").build();
        var candidate = RunEntity.builder().id(candidateId).status(RunStatus.CREATED).benchmarkProtected(true).build();
        var runs = mock(ExecutionRunRepository.class);
        when(runs.findById(sourceId)).thenReturn(Optional.of(source));
        when(runs.findById(candidateId)).thenReturn(Optional.of(candidate));
        var repositories = mock(RunRepositoryRepository.class);
        when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(sourceId)).thenReturn(List.of());
        var paths = mock(RunWorkspacePaths.class);
        when(paths.resolveRunWorkspaceRoot(source)).thenReturn(sourceRoot);
        when(paths.resolveRunWorkspaceRoot(candidate)).thenReturn(root.resolve("candidate"));
        var baskets = mock(BenchmarkBasketService.class);
        when(baskets.health(sourceId, List.of("code"))).thenReturn(
                new BenchmarkBasketService.Health(Instant.now(), "HEALTHY", null, Map.of()));
        var execution = mock(ExecutionStartUseCase.class);
        when(execution.createRun(any(), isNull())).thenReturn(candidate);
        new BenchmarkDispatcher(jdbc, baskets, runs, repositories, paths, mock(RunStateTxService.class),
                execution, null, null, null, json).tick();

        var command = ArgumentCaptor.forClass(CreateRunCommand.class);
        verify(execution).createRun(command.capture(), isNull());
        assertEquals(model, command.getValue().runModel());
        assertEquals("challenger@1", command.getValue().flowCanonicalName());
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, caseId));
        verify(execution, atLeastOnce()).dispatchStartRun(candidateId);
        assertEquals(base, git(root.resolve("candidate/code"), "rev-parse", "HEAD"));
    }

    private static String git(Path dir, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", dir.toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        assertEquals(0, process.waitFor(), output);
        return output;
    }
}
