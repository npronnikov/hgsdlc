package ru.hgd.sdlc.benchmark.dispatch;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchGatesMode;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.Optional;
import java.util.UUID;

class BenchGatePolicyServiceTest {

    private static final UUID RUN_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");

    private final BenchSuiteRepository suiteRepository = Mockito.mock(BenchSuiteRepository.class);
    private final BenchGatePolicyService service = new BenchGatePolicyService(suiteRepository);

    private BenchCellEntity cell;
    private BenchSuiteEntity suite;
    private RunEntity benchmarkRun;

    @BeforeEach
    void setUp() {
        UUID suiteId = UUID.randomUUID();
        cell = BenchCellEntity.builder().id(UUID.randomUUID()).suiteId(suiteId).build();
        suite = BenchSuiteEntity.builder().id(suiteId).build();
        benchmarkRun = RunEntity.builder().id(RUN_ID).launchSource(RunLaunchSource.BENCHMARK).build();
        Mockito.when(suiteRepository.findCellByRunId(RUN_ID)).thenReturn(Optional.of(cell));
        Mockito.when(suiteRepository.findSuiteById(cell.getSuiteId())).thenReturn(Optional.of(suite));
    }

    @Test
    void manualGatesSuiteAllowsHumanDecision() {
        suite.setGates(BenchGatesMode.MANUAL);
        Assertions.assertTrue(service.isManualAllowed(RUN_ID));
    }

    @Test
    void autoApproveSuiteDeniesHumanDecision() {
        suite.setGates(BenchGatesMode.AUTO_APPROVE);
        Assertions.assertFalse(service.isManualAllowed(RUN_ID));
    }

    @Test
    void runOutsideCellsGetsNoManualDecision() {
        Mockito.when(suiteRepository.findCellByRunId(RUN_ID)).thenReturn(Optional.empty());
        Assertions.assertFalse(service.isManualAllowed(RUN_ID));
    }

    @Test
    void sentinelSystemActorPassesAutoApprovePolicy() {
        suite.setGates(BenchGatesMode.AUTO_APPROVE);
        service.enforceHumanDecisionAllowed(benchmarkRun, BenchGatePolicyService.benchmarkSystemUser());
    }

    @Test
    void realAccountWithSystemUsernameIsDeniedOnAutoApproveSuite() {
        suite.setGates(BenchGatesMode.AUTO_APPROVE);
        User impostor = User.builder()
                .id(UUID.randomUUID())
                .username(BenchGatePolicyService.SYSTEM_USERNAME)
                .build();
        Assertions.assertThrows(ForbiddenException.class,
                () -> service.enforceHumanDecisionAllowed(benchmarkRun, impostor));
    }

    @Test
    void humanPassesOnlyOnManualSuite() {
        suite.setGates(BenchGatesMode.MANUAL);
        User human = User.builder().id(UUID.randomUUID()).username("alice").build();
        service.enforceHumanDecisionAllowed(benchmarkRun, human);

        suite.setGates(BenchGatesMode.AUTO_APPROVE);
        Assertions.assertThrows(ForbiddenException.class,
                () -> service.enforceHumanDecisionAllowed(benchmarkRun, human));
    }

    @Test
    void nonBenchmarkRunIgnoresPolicy() {
        suite.setGates(BenchGatesMode.AUTO_APPROVE);
        RunEntity consoleRun = RunEntity.builder().id(RUN_ID).launchSource(RunLaunchSource.RUN_CONSOLE).build();
        User human = User.builder().id(UUID.randomUUID()).username("alice").build();
        service.enforceHumanDecisionAllowed(consoleRun, human);
    }
}
