package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGatePolling;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.settings.OperationalSettingsReader;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
public class WorkerRuntimeTimersConfiguration {
    @Bean
    OperationalSettingsReader operationalSettingsReader(WorkerSettingQueries repository, SettingsNormalizer normalizer) {
        return new OperationalSettingsReader(repository, normalizer);
    }

    @Bean
    AcpProcessSweeper acpProcessSweeper(AcpProcessManager processManager, OperationalSettingsReader settings) {
        return new AcpProcessSweeper(processManager, settings::getAcpGateIdleTimeoutSeconds);
    }

    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    WorkerRouteDirectory workerRouteDirectory(WorkerRegistryRepository registry, SettingsRepository settings) {
        return new WorkerRouteDirectory(registry, settings);
    }

    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    ScheduledTaskRegistrar ownedWorkerTimers(SettingsRepository settings,
            WorkerRegistrationSession session, OwnedRunDispatcher dispatcher,
            WorkerRuntimeLifecycle lifecycle, ObjectProvider<WorkerModelDiscovery> models, WorkerSettingsPolling polling,
            @Value("${hgsdlc.worker.settings-poll-interval:60s}") Duration legacySettingsInterval, JobRegistry jobs) {
        return new WorkerRuntimeSchedule(settings::findById, jobs, legacySettingsInterval)
                .createTasks(session, dispatcher, polling::requestRefresh,
                        lifecycle::pollOperatorShutdown, () -> models.ifAvailable(WorkerModelDiscovery::wake));
    }

    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
    OwnedExternalGatePolling ownedExternalGatePolling(WorkerRegistrationSession session, RunWorkerQueueRepository queue,
            RunActivityRegistry activities, OwnedExternalGateWorker gates, OwnedRunDispatcher dispatcher) {
        return new OwnedExternalGatePolling(session, queue, activities, gates, dispatcher);
    }

    @Bean
    @Conditional({WorkerExecutionMode.V2Schema.class, LegacyTimers.class})
    ScheduledTaskRegistrar externalGatePollTimer(OwnedExternalGatePolling polling, JobRegistry jobs) {
        return WorkerRuntimeSchedule.createExternalGatePollTasks(jobs, polling::pollDue);
    }

    static final class LegacyTimers implements Condition {
        @Override public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return SystemJobs.legacyTimers(context.getEnvironment());
        }
    }
}
