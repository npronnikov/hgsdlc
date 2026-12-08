package ru.hgd.sdlc.adapters.plugin.executor;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;

import java.util.UUID;

@Component
public class LocalRunWorkerAdapter implements RunWorkerAdapter {
    private final ExecutionStartUseCase runs;

    public LocalRunWorkerAdapter(ExecutionStartUseCase runs) {
        this.runs = runs;
    }

    @Override
    public void wake(UUID runId) {
        runs.dispatchStartRun(runId);
    }
}
