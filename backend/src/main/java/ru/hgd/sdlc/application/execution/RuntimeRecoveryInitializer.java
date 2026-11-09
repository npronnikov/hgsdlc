package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePollingWorker;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class RuntimeRecoveryInitializer implements ApplicationRunner {
    private final ExecutionCommandUseCase executionCommandUseCase;
    private ExternalGatePollingWorker externalGatePollingWorker;

    public RuntimeRecoveryInitializer(ExecutionCommandUseCase executionCommandUseCase) {
        this.executionCommandUseCase = executionCommandUseCase;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setExternalGatePollingWorker(ExternalGatePollingWorker externalGatePollingWorker) {
        this.externalGatePollingWorker = externalGatePollingWorker;
    }

    @Override
    public void run(ApplicationArguments args) {
        executionCommandUseCase.recoverActiveRuns();
        if (externalGatePollingWorker != null) {
            externalGatePollingWorker.recoverAfterRestart();
        }
    }
}
