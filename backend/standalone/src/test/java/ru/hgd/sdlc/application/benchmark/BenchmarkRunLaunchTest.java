package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceRunsService;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkRunLaunchTest {
    @Test
    void repeatedLaunchesKeepSeparateCasesAndTheSameConfigurationFingerprint() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:benchmark-run-launch-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                "sa", ""));
        jdbc.execute("""
                CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, benchmark_id UUID, benchmark_version BIGINT,
                    project_id UUID, basket_id UUID, reference_flow VARCHAR(255), challenger_flow VARCHAR(255),
                    comparison_mode VARCHAR(16), gate_mode VARCHAR(16), status VARCHAR(32), config_json CLOB,
                    config_hash VARCHAR(64), judge_config_id UUID, created_by VARCHAR(128),
                    created_at TIMESTAMP WITH TIME ZONE, started_at TIMESTAMP WITH TIME ZONE,
                    finished_at TIMESTAMP WITH TIME ZONE, resource_version BIGINT NOT NULL DEFAULT 0)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_judge_configs(id UUID PRIMARY KEY, benchmark_run_id UUID,
                    name VARCHAR(255), model VARCHAR(255), instruction CLOB, skills_json CLOB,
                    subagents_json CLOB, schema_json CLOB, schema_hash VARCHAR(64),
                    created_at TIMESTAMP WITH TIME ZONE, resource_version BIGINT NOT NULL DEFAULT 0)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID, ordinal INT,
                    source_run_id UUID, source_run_uuid UUID, candidate_run_id UUID, candidate_run_uuid UUID,
                    source_manifest_json CLOB, feature_request CLOB, status VARCHAR(32), candidate_status VARCHAR(32),
                    judge_status VARCHAR(32), availability_status VARCHAR(32), health_reason CLOB,
                    health_checked_at TIMESTAMP WITH TIME ZONE, error_code VARCHAR(128), error_message CLOB,
                    resource_version BIGINT NOT NULL DEFAULT 0)
                """);
        jdbc.execute("CREATE TABLE benchmark_basket_cases(id UUID PRIMARY KEY, source_manifest_json CLOB)");
        jdbc.execute("CREATE TABLE runs(id UUID PRIMARY KEY, status VARCHAR(32), current_node_id VARCHAR(255), error_code VARCHAR(128), error_message CLOB)");

        UUID benchmarkId = UUID.randomUUID();
        UUID basketId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        UUID basketCaseId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_basket_cases(id,source_manifest_json) VALUES(?,?)", basketCaseId, "{}");
        var basket = new BenchmarkBasketService.Basket(basketId, projectId, "reference@1", List.of("api"), 1,
                List.of(new BenchmarkBasketService.BasketCase(basketCaseId, sourceId, "Feature", "HEALTHY",
                        null, Instant.now())));
        BenchmarkBasketService baskets = mock(BenchmarkBasketService.class);
        when(baskets.get(basketId)).thenReturn(basket);
        when(baskets.health(sourceId, List.of("api"))).thenReturn(
                new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of()));
        ExecutionRunRepository sourceRuns = mock(ExecutionRunRepository.class);
        when(sourceRuns.findByIdForUpdate(sourceId)).thenReturn(Optional.of(RunEntity.builder().id(sourceId).build()));
        WorkflowRepository flows = mock(WorkflowRepository.class);
        FlowVersion reference = FlowVersion.builder().flowId("reference").status(FlowStatus.PUBLISHED)
                .flowYaml("yaml").codingAgent("qwen").build();
        FlowVersion challenger = FlowVersion.builder().flowId("challenger").status(FlowStatus.DRAFT)
                .flowYaml("yaml").codingAgent("qwen").build();
        when(flows.findFirstByCanonicalName("reference@1")).thenReturn(Optional.of(reference));
        when(flows.findFirstByCanonicalName("challenger@1")).thenReturn(Optional.of(challenger));
        FlowYamlParser parser = mock(FlowYamlParser.class);
        FlowModel flow = FlowModel.builder().nodes(List.of()).build();
        when(parser.parse("yaml")).thenReturn(flow);
        MultirepoFlowPathService paths = mock(MultirepoFlowPathService.class);
        when(paths.extractProjectPathAliases(flow)).thenReturn(Set.of());
        RunModelResolutionService models = mock(RunModelResolutionService.class);
        when(models.loadModels("qwen")).thenReturn(List.of(new AcpModelInfo("model", "Model", ""),
                new AcpModelInfo("candidate-a", "Candidate A", ""), new AcpModelInfo("candidate-b", "Candidate B", "")));
        AiInstructionEnvVarScanner envVars = mock(AiInstructionEnvVarScanner.class);
        when(envVars.collectRequiredEnvVars(flow)).thenReturn(Set.of());
        var json = new ObjectMapper();
        var projects = mock(ProjectRepository.class);
        when(projects.lockById(projectId)).thenReturn(Optional.of(Project.builder().id(projectId)
                .status(ProjectStatus.ACTIVE).build()));
        var service = new BenchmarkRunService(jdbc, baskets, new BenchmarkSourceRunsService(sourceRuns, null), flows, parser, paths, json,
                new BenchmarkJudgeDefaults(json), mock(BenchmarkJudgeCatalog.class), models, envVars,
                mock(ExternalGateBindingService.class), projects);
        var config = new BenchmarkRunService.DraftRequest(basketId, "challenger@1", "AUTOMATIC",
                "Judge", "model", "en", "", List.of(), List.of(), null, Map.of(), Map.of(), null);

        var first = service.launch(benchmarkId, 2, config, "actor");
        var second = service.launch(benchmarkId, 2, config, "actor");

        assertNotEquals(first.id(), second.id());
        assertEquals(benchmarkId, first.benchmarkId());
        assertEquals(benchmarkId, second.benchmarkId());
        assertEquals("RUNNING", first.status());
        assertEquals("RUNNING", second.status());
        assertEquals(1, first.cases().size());
        assertEquals(1, second.cases().size());
        assertNotEquals(first.cases().getFirst().id(), second.cases().getFirst().id());
        assertEquals(first.configHash(), second.configHash());

        var modelA = new BenchmarkRunService.DraftRequest(basketId, "challenger@1", "AUTOMATIC",
                "Judge", "model", "en", "", List.of(), List.of(), null, Map.of(), Map.of(), " candidate-a ");
        var modelB = new BenchmarkRunService.DraftRequest(basketId, "challenger@1", "AUTOMATIC",
                "Judge", "model", "en", "", List.of(), List.of(), null, Map.of(), Map.of(), "candidate-b");
        service.validateDraft(modelA);
        var runA = service.launch(benchmarkId, 3, modelA, "actor");
        var runB = service.launch(benchmarkId, 4, modelB, "actor");
        assertEquals("candidate-a", service.get(runA.id()).runModel());
        assertEquals("candidate-b", service.get(runB.id()).runModel());
        assertNotEquals(runA.configHash(), runB.configHash());
        assertNotEquals(first.configHash(), runA.configHash());
        assertEquals("candidate-a", json.readTree(jdbc.queryForObject(
                "SELECT config_json FROM benchmark_runs WHERE id=?", String.class, runA.id())).path("run_model").asText());
        assertEquals("model", jdbc.queryForObject("SELECT model FROM benchmark_judge_configs WHERE benchmark_run_id=?",
                String.class, runA.id()));
        org.junit.jupiter.api.Assertions.assertNull(first.runModel());

        when(models.loadModels("qwen")).thenReturn(List.of(new AcpModelInfo("model", "Model", "")));
        assertThrows(ValidationException.class, () -> service.validateDraft(modelA));
        assertThrows(ValidationException.class, () -> service.launch(benchmarkId, 3, modelA, "actor"));

        reference.setStatus(FlowStatus.DRAFT);
        assertThrows(ValidationException.class, () -> service.validateDraft(config));
    }
}
