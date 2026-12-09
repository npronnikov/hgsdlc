package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("workerWriterFence")
final class WorkerWriterFenceHealthIndicator implements HealthIndicator {
    private final ObjectProvider<WorkerRuntimeLifecycle> worker;

    WorkerWriterFenceHealthIndicator(ObjectProvider<WorkerRuntimeLifecycle> worker) {
        this.worker = worker;
    }

    @Override
    public Health health() {
        var runtime = worker.getIfAvailable();
        return runtime == null || runtime.isReadyForTraffic() ? Health.up().build() : Health.outOfService().build();
    }
}
