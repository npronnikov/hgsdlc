package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.List;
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

}
