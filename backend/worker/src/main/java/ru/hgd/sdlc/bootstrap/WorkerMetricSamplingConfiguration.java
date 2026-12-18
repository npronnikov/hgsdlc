package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.TaskScheduler;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultSystemMetricsAdapter;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.settings.OperationalSettingsReader;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule.Timing;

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
            ServerMetricStore samples, ClockPort clock) {
        return new ServerMetricSamplerService(systemMetrics, samples, clock);
    }

    @Bean
    @ConditionalOnMissingBean(ServerMetricSettings.class)
    ServerMetricSettings workerMetricSettings(OperationalSettingsReader settings) {
        return settings::readMetricSchedule;
    }

    @Bean
    ServerMetricSamplerJob serverMetricSamplerJob(ServerMetricSamplerService sampler, ServerMetricSettings settings,
            TaskScheduler scheduler, ObjectProvider<WorkerSettingsPolling> polling, JobRegistry jobRegistry) {
        var job = new ServerMetricSamplerJob(sampler, settings, scheduler, () -> polling.getIfAvailable() != null);
        jobRegistry.track(SystemJobs.SERVER_METRIC_SAMPLE, () -> {
            var interval = job.activeInterval();
            return interval == null ? null : Timing.fixedRate(interval);
        }, job::stop);
        if (jobRegistry.legacyTimers()) {
            jobRegistry.cron(SystemJobs.WORKER_METRIC_PRUNE, ServerMetricSamplerJob.class, metrics -> metrics::pruneWorkerSamples);
        }
        return job;
    }
}
