package ru.hgd.sdlc.application.execution;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePollingWorker;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Component
public class RuntimeRecoveryInitializer implements ApplicationRunner {
    private final ExecutionCommandUseCase executionCommandUseCase;
    private ExternalGatePollingWorker externalGatePollingWorker;
    private boolean standalone = true;

    public RuntimeRecoveryInitializer(ExecutionCommandUseCase executionCommandUseCase) {
        this.executionCommandUseCase = executionCommandUseCase;
    }

    @Autowired(required = false)
    void setExternalGatePollingWorker(ExternalGatePollingWorker externalGatePollingWorker) {
        this.externalGatePollingWorker = externalGatePollingWorker;
    }

    @Autowired
    void configureRole(@Value("${hgsdlc.application.role:standalone}") String role) {
        standalone = "standalone".equalsIgnoreCase(role.trim());
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!standalone) {
            return;
        }
        executionCommandUseCase.recoverActiveRuns();
        if (externalGatePollingWorker != null) {
            externalGatePollingWorker.recoverAfterRestart();
        }
    }
}
