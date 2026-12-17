package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BenchmarkDefinitionServiceTest {
    @Test
    void savingConfigurationDoesNotLaunchAndRepeatedLaunchesUseTheSameDefinition() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:benchmark-def-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("""
                CREATE TABLE benchmarks(id UUID PRIMARY KEY, project_id UUID NOT NULL, basket_id UUID NOT NULL UNIQUE,
                    config_json CLOB NOT NULL, created_by VARCHAR(128) NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL, updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    resource_version BIGINT NOT NULL DEFAULT 0)
                """);
        BenchmarkBasketService baskets = mock(BenchmarkBasketService.class);
        BenchmarkRunService runs = mock(BenchmarkRunService.class);
        UUID basketId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        var basket = new BenchmarkBasketService.Basket(basketId, projectId, "reference@1", List.of("api"),
                2, List.of());
        when(baskets.get(basketId)).thenReturn(basket);
        when(runs.listForBenchmark(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        BenchmarkDefinitionService service = new BenchmarkDefinitionService(jdbc, new ObjectMapper(), baskets, runs);
        service.configureLaunchTransaction(new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        var config = new BenchmarkRunService.DraftRequest(basketId, "challenger@1", "AUTOMATIC",
                "Judge", "model", "ru", "", List.of(), List.of(), null,
                Map.of("TOKEN", "secret"), Map.of(), "candidate-a");
        var update = new BenchmarkRunService.DraftRequest(basketId, "challenger@1", "AUTOMATIC",
                "Judge", "model", "ru", "", List.of(), List.of(), null, Map.of(), Map.of(), "candidate-b");

        var saved = service.create(config, "operator");
        assertEquals(0, saved.resourceVersion());
        assertEquals("candidate-a", saved.config().runModel());
        assertEquals(Map.of(), saved.config().env());
        assertEquals(List.of("TOKEN"), saved.envKeys());
        verify(runs, org.mockito.Mockito.never()).launchWithLockedProject(saved.id(), 0, config, "operator", null);

        var edited = service.update(saved.id(), update, saved.resourceVersion());
        assertEquals(1, edited.resourceVersion());
        assertEquals("candidate-b", edited.config().runModel());
        assertThrows(ConflictException.class, () -> service.update(saved.id(), update, 0));

        service.launch(saved.id(), 1, 2, "operator");
        service.launch(saved.id(), 1, 2, "operator");
        var launched = new BenchmarkRunService.DraftRequest(basketId, "challenger@1", "AUTOMATIC",
                "Judge", "model", "ru", "", List.of(), List.of(), null,
                Map.of("TOKEN", "secret"), Map.of(), "candidate-b");
        verify(runs, org.mockito.Mockito.times(2)).launchWithLockedProject(saved.id(), 1, launched, "operator", null);
    }
    @Test
    void legacyDefinitionWithoutCandidateModelRemainsReadable() throws Exception {
        var config = new ObjectMapper().readValue("""
                {"challengerFlow":"challenger@1","judgeModel":"judge","env":{},"externalGateBindings":{}}
                """, BenchmarkRunService.DraftRequest.class);
        org.junit.jupiter.api.Assertions.assertNull(config.runModel());
        assertEquals("judge", config.judgeModel());
    }

    @Test
    void registryAggregatesCasesAndRunsIndependentlyAndRespectsProjectScope() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:benchmark-registry-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE benchmarks(id UUID, project_id UUID, basket_id UUID, updated_at TIMESTAMP WITH TIME ZONE, config_json CLOB)");
        jdbc.execute("CREATE TABLE benchmark_baskets(id UUID, reference_flow VARCHAR(255))");
        jdbc.execute("CREATE TABLE benchmark_basket_cases(basket_id UUID)");
        jdbc.execute("CREATE TABLE benchmark_runs(id UUID, benchmark_id UUID, status VARCHAR(32), created_at TIMESTAMP WITH TIME ZONE)");
        jdbc.execute("CREATE TABLE benchmark_run_cases(benchmark_run_id UUID, status VARCHAR(32), health_checked_at TIMESTAMP WITH TIME ZONE)");
        UUID projectId = UUID.randomUUID();
        UUID definition = UUID.randomUUID();
        UUID emptyDefinition = UUID.randomUUID();
        UUID basket = UUID.randomUUID();
        UUID emptyBasket = UUID.randomUUID();
        UUID foreignProject = UUID.randomUUID();
        UUID foreignBasket = UUID.randomUUID();
        var config = "{\"challengerFlow\":\"challenger@1\",\"gateMode\":\"AUTOMATIC\"}";
        jdbc.update("INSERT INTO benchmark_baskets VALUES (?, 'reference@1'), (?, 'reference@2'), (?, 'foreign')", basket, emptyBasket, foreignBasket);
        jdbc.update("INSERT INTO benchmarks VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?)", definition, projectId, basket, config);
        jdbc.update("INSERT INTO benchmarks VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?)", emptyDefinition, projectId, emptyBasket, config);
        jdbc.update("INSERT INTO benchmarks VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?)", UUID.randomUUID(), foreignProject, foreignBasket, config);
        jdbc.update("INSERT INTO benchmark_basket_cases VALUES (?), (?)", basket, basket);
        UUID completed = UUID.randomUUID();
        UUID running = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_runs VALUES (?, ?, 'COMPLETED', TIMESTAMP '2026-01-01 00:00:00'), (?, ?, 'RUNNING', TIMESTAMP '2026-01-02 00:00:00')",
                completed, definition, running, definition);
        jdbc.update("INSERT INTO benchmark_run_cases VALUES (?, 'DONE', TIMESTAMP '2026-01-01 00:00:00'), (?, 'ASSISTANCE_REQUIRED', TIMESTAMP '2026-01-02 00:00:00'), (?, 'ASSISTANCE_REQUIRED', TIMESTAMP '2026-01-03 00:00:00')",
                completed, running, running);
        var service = new BenchmarkDefinitionService(jdbc, new ObjectMapper(), mock(BenchmarkBasketService.class), mock(BenchmarkRunService.class));

        var rows = service.registry(List.of(projectId));
        assertEquals(2, rows.size());
        var row = rows.stream().filter(item -> item.id().equals(definition)).findFirst().orElseThrow();
        assertEquals("reference@1", row.referenceFlow());
        assertEquals("challenger@1", row.challengerFlow());
        assertEquals("AUTOMATIC", row.gateMode());
        assertEquals(2, row.basketCaseCount());
        assertEquals(2, row.runCount());
        assertEquals(1, row.completedRunCount());
        assertEquals(3, row.runCaseCount());
        assertEquals(1, row.assistanceRequiredRunCount());
        assertEquals("RUNNING", row.lastRunStatus());
        org.junit.jupiter.api.Assertions.assertTrue(row.hasRunningRun());
        org.junit.jupiter.api.Assertions.assertNotNull(row.latestHealthCheck());
        var empty = rows.stream().filter(item -> item.id().equals(emptyDefinition)).findFirst().orElseThrow();
        assertEquals(0, empty.runCount());
        assertEquals(0, empty.runCaseCount());
        org.junit.jupiter.api.Assertions.assertNull(empty.lastRunStatus());
        org.junit.jupiter.api.Assertions.assertNull(empty.latestHealthCheck());
        org.junit.jupiter.api.Assertions.assertFalse(empty.hasRunningRun());
        assertEquals(List.of(), service.registry(List.of()));

        List<UUID> scope = new ArrayList<>();
        scope.add(projectId);
        for (int index = 1; index < 50; index++) {
            UUID nextProject = UUID.randomUUID();
            UUID nextBasket = UUID.randomUUID();
            scope.add(nextProject);
            jdbc.update("INSERT INTO benchmark_baskets VALUES (?, 'reference@1')", nextBasket);
            jdbc.update("INSERT INTO benchmarks VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?)", UUID.randomUUID(), nextProject, nextBasket, config);
        }
        JdbcTemplate countedJdbc = org.mockito.Mockito.spy(jdbc);
        var countedService = new BenchmarkDefinitionService(countedJdbc, new ObjectMapper(),
                mock(BenchmarkBasketService.class), mock(BenchmarkRunService.class));
        for (int projects : List.of(1, 10, 50)) {
            org.mockito.Mockito.clearInvocations(countedJdbc);
            assertEquals(projects + 1, countedService.registry(scope.subList(0, projects)).size());
            verify(countedJdbc).query(org.mockito.ArgumentMatchers.any(PreparedStatementCreator.class),
                    org.mockito.ArgumentMatchers.<RowMapper<BenchmarkDefinitionService.RegistryRow>>any());
        }
    }

}
