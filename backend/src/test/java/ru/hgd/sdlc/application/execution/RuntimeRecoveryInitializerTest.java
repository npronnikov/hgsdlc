package ru.hgd.sdlc.application.execution;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePollingWorker;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

class RuntimeRecoveryInitializerTest {

    @Test
    void recoversActiveRunsBeforeTerminalExternalGates() {
        ExecutionCommandUseCase commands = mock(ExecutionCommandUseCase.class);
        ExternalGatePollingWorker gates = mock(ExternalGatePollingWorker.class);
        RuntimeRecoveryInitializer initializer = new RuntimeRecoveryInitializer(commands);
        initializer.setExternalGatePollingWorker(gates);

        initializer.run(null);

        var order = inOrder(commands, gates);
        order.verify(commands).recoverActiveRuns();
        order.verify(gates).recoverAfterRestart();
    }
}
