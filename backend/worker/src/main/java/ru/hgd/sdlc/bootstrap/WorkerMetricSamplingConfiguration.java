package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.TaskScheduler;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultSystemMetricsAdapter;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
@Import(WorkerMetricOwnershipConfiguration.class)
public class WorkerMetricSamplingConfiguration {
    @Bean
    SystemMetricsPort systemMetricsPort() {
        return new DefaultSystemMetricsAdapter();
    }

    @Bean
    ServerMetricSamplerService serverMetricSamplerService(SystemMetricsPort systemMetrics,
            ServerMetricSampleRepository samples, ClockPort clock) {
        return new ServerMetricSamplerService(systemMetrics, samples, clock);
    }

    @Bean
    ServerMetricSamplerJob serverMetricSamplerJob(ServerMetricSamplerService sampler, ServerMetricSettings settings,
            TaskScheduler scheduler) {
        return new ServerMetricSamplerJob(sampler, settings, scheduler);
    }
}
