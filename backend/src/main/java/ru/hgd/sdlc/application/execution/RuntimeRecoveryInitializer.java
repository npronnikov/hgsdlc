package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class RuntimeRecoveryInitializer implements ApplicationRunner {
    private final ExecutionCommandUseCase executionCommandUseCase;

    public RuntimeRecoveryInitializer(ExecutionCommandUseCase executionCommandUseCase) {
        this.executionCommandUseCase = executionCommandUseCase;
    }

    @Override
    public void run(ApplicationArguments args) {
        executionCommandUseCase.recoverActiveRuns();
    }
}
