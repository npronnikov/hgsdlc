package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BenchGatePolicyServiceTest {
    @Test
    void assistanceAllowsInputButStillBlocksApprovalAndTakeover() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:bench-gate-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE benchmark_runs (id UUID PRIMARY KEY, gate_mode VARCHAR(16))");
        jdbc.execute("CREATE TABLE benchmark_run_cases (benchmark_run_id UUID, candidate_run_id UUID, status VARCHAR(32))");
        UUID benchmarkId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_runs(id, gate_mode) VALUES(?,?)", benchmarkId, "AUTOMATIC");
        jdbc.update("INSERT INTO benchmark_run_cases(benchmark_run_id, candidate_run_id, status) VALUES(?,?,?)",
                benchmarkId, candidateId, "ASSISTANCE_REQUIRED");
        BenchGatePolicyService policy = new BenchGatePolicyService(jdbc);
        RunEntity candidate = RunEntity.builder().id(candidateId).launchSource(RunLaunchSource.BENCHMARK).build();
        User human = User.builder().id(UUID.randomUUID()).username("operator").enabled(true).build();

        assertDoesNotThrow(() -> policy.enforceHumanInputAllowed(candidate, human));
        assertThrows(ForbiddenException.class, () -> policy.enforceHumanDecisionAllowed(candidate, human));
    }
}
