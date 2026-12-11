package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component("workerWriterFence")
final class WorkerWriterFenceHealthIndicator implements HealthIndicator {
    private final ObjectProvider<WorkerWriterFenceReadiness> worker;
    private final ApplicationRole role;

    WorkerWriterFenceHealthIndicator(ObjectProvider<WorkerWriterFenceReadiness> worker, Environment environment) {
        this.worker = worker;
        this.role = ApplicationRole.read(environment);
    }

    @Override
    public Health health() {
        var runtime = worker.getIfAvailable();
        boolean available = runtime == null || runtime.isReadyForTraffic()
                || (role == ApplicationRole.STANDALONE && runtime.isOperatorStopping());
        return available ? Health.up().build() : Health.outOfService().build();
    }
}
