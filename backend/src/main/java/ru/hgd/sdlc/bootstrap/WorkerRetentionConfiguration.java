package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedWorkspaceRetentionStoreImpl;
import ru.hgd.sdlc.adapters.plugin.shared.OwnedRunWorkspaceRetentionArea;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspaceRetention;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerRuntimeConfiguration.RuntimeRole.class)
@ConditionalOnProperty(name = {"hgsdlc.worker.enabled", WorkerSchemaRuntimeConfiguration.SCHEMA_ENABLED}, havingValue = "true")
class WorkerRetentionConfiguration {
    @Bean
    OwnedRunWorkspaceRetention ownedRunWorkspaceRetention(WorkerRegistrationSession registration,
            WorkerRegistryRepository registry, RunActivityRegistry activities, JdbcTemplate jdbc,
            WorkerProcessConfiguration.WorkerProcessResources resources, SystemSettingStore settings,
            DiskSpacePort disks, ClockPort clock, RunWorkspaceCleanupLogRepository logs,
            PlatformTransactionManager transactions) {
        return new OwnedRunWorkspaceRetention(registration, registry, activities, new OwnedWorkspaceRetentionStoreImpl(jdbc),
                new OwnedRunWorkspaceRetentionArea(resources.root(), resources.lease(), resources.processes()), settings, disks, clock, logs,
                transactions);
    }

    // Owned roles exclude the legacy global job from component scanning.
    @Bean
    RunWorkspaceCleanupJob ownedRunWorkspaceCleanupJob(RunWorkspaceCleanupService service,
            SystemSettingStore settings, TaskScheduler taskScheduler) {
        return new RunWorkspaceCleanupJob(service, settings, taskScheduler);
    }
}
