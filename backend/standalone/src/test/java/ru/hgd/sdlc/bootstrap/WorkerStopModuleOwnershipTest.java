package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.adapters.rest.runtime.WorkerDrainController;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.in.WorkerOperatorDrainUseCase;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopHandler;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.WorkerOperatorDrain;

import static org.assertj.core.api.Assertions.assertThat;

class WorkerStopModuleOwnershipTest {
    @Test
    void orchestrationOwnsDurableStopAndWorkerControlCommands() {
        assertInModule(RunWork.class, OwnedRunStopService.class, WorkerOperatorDrainUseCase.class,
                WorkerOperatorDrain.class);
        assertInModule(BenchmarkBasketService.class, OwnedBenchmarkShutdownRepository.class);
    }

    @Test
    void apiOwnsPublicWorkerControlRoutes() {
        assertInModule(RunWorkspaceReadController.class, WorkerDrainController.class);
    }

    @Test
    void orchestrationExecutionOwnsStopTransitionsAndWorkerOwnsPhysicalDrain() {
        assertInModule(RunStepService.class, OwnedRunStopHandler.class, OwnedRunStopFinalizer.class);
        assertInModule(WorkerRunProcesses.class, WorkerShutdownWork.class,
                WorkerRuntimeLifecycle.class, WorkerDrainConfiguration.class);
        assertThat(RunStepService.class.getProtectionDomain().getCodeSource().getLocation())
                .isNotEqualTo(WorkerRunProcesses.class.getProtectionDomain().getCodeSource().getLocation());
    }

    private static void assertInModule(Class<?> anchor, Class<?>... components) {
        var location = anchor.getProtectionDomain().getCodeSource().getLocation();
        for (var component : components) {
            assertThat(component.getProtectionDomain().getCodeSource().getLocation())
                    .as("module containing %s", component.getName())
                    .isEqualTo(location);
        }
    }
}
