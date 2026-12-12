package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.adapters.rest.runtime.WorkerDrainController;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.in.WorkerOperatorDrainUseCase;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopHandler;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.WorkerOperatorDrain;

import static org.assertj.core.api.Assertions.assertThat;

class WorkerStopModuleOwnershipTest {
    @Test
    void coreOwnsDurableStopAndWorkerControlCommands() {
        assertInModule(RunWork.class, OwnedRunStopService.class, WorkerOperatorDrainUseCase.class,
                WorkerOperatorDrain.class, OwnedBenchmarkShutdownRepository.class);
    }

    @Test
    void apiOwnsPublicWorkerControlRoutes() {
        assertInModule(RunWorkspaceReadController.class, WorkerDrainController.class);
    }

    @Test
    void workerOwnsStopExecutionAndLocalDrain() {
        assertInModule(WorkerRunProcesses.class, OwnedRunStopHandler.class, WorkerShutdownWork.class,
                OwnedRunStopFinalizer.class, WorkerRuntimeLifecycle.class, WorkerDrainConfiguration.class);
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
