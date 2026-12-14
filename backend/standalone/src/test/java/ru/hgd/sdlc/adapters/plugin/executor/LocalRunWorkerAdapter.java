package ru.hgd.sdlc.adapters.plugin.executor;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;

import java.util.UUID;

@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Component
public class LocalRunWorkerAdapter implements RunWorkerAdapter {
    private final RuntimeCommandService runs;

    public LocalRunWorkerAdapter(RuntimeCommandService runs) {
        this.runs = runs;
    }

    @Override
    public void wake(UUID runId) {
        runs.onWorkerWake(runId);
    }
}
