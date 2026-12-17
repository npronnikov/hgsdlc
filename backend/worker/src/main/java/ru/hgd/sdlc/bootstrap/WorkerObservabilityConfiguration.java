package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimeStatusPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.RunExecutionPool;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.LocalWorkerObservability;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.serverstate.service.WorkerObservabilityProbe;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})
public class WorkerObservabilityConfiguration {
    @Bean
    LocalWorkerObservability localWorkerObservability(WorkerRegistrationSession registration,
            WorkerRegistryRepository registry, ServerMetricSampleRepository samples, AcpRuntimeStatusPort acp,
            @Qualifier("applicationTaskExecutor") ObjectProvider<ThreadPoolTaskExecutor> executor,
            ObjectProvider<RunExecutionPool> runPool,
            DiskSpacePort disks, ClockPort clock, JobRegistry jobs) {
        return new WorkerObservabilityProbe(registration, registry, samples, acp, executor, runPool, disks, clock,
                jobs::schedules);
    }
}
