package ru.hgd.sdlc.application.execution.service;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;

@Component
public class RuntimeExecutorSizing {
    private final ThreadPoolTaskExecutor executor;
    private final RunExecutionPool runs;
    private final AcpProcessSettings settings;

    @org.springframework.beans.factory.annotation.Autowired
    public RuntimeExecutorSizing(
            @org.springframework.beans.factory.annotation.Qualifier("applicationTaskExecutor")
            org.springframework.beans.factory.ObjectProvider<ThreadPoolTaskExecutor> executor,
            org.springframework.beans.factory.ObjectProvider<RunExecutionPool> runs,
            AcpProcessSettings settings) {
        this(executor.getIfAvailable(), runs.getIfAvailable(), settings);
    }

    public RuntimeExecutorSizing(ThreadPoolTaskExecutor executor, AcpProcessSettings settings) {
        this(executor, null, settings);
    }

    private RuntimeExecutorSizing(ThreadPoolTaskExecutor executor, RunExecutionPool runs, AcpProcessSettings settings) {
        this.executor = executor;
        this.runs = runs;
        this.settings = settings;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() { resize(settings.getAcpCapacityLimits().total()); }

    @TransactionalEventListener(fallbackExecution = true)
    public void onSettingsUpdated(RuntimeSettingsUpdatedEvent event) {
        // Updates are serialized through transaction completion. Use the committed snapshot,
        // without requesting another DB connection from an after-commit listener.
        if (event.capacityLimits() != null) resize(event.capacityLimits().total());
    }

    private synchronized void resize(int total) {
        int size = sizeFor(total);
        if (runs != null) {
            runs.resize(size);
        }
        if (executor == null) return; // A custom executor (e.g. deterministic tests) owns its own sizing.
        if (size > executor.getMaxPoolSize()) executor.setMaxPoolSize(size);
        executor.setCorePoolSize(size);
        executor.setMaxPoolSize(size);
    }

    public static int sizeFor(int total) {
        return Math.max(8, total + 4);
    }
}
