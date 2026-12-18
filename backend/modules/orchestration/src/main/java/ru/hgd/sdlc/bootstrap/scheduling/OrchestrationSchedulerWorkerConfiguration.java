package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerWorkerAdmissionAdapter;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerWorkerDirectoryAdapter;

@Configuration(proxyBeanMethods = false)
@Import({SchedulerWorkerAdmissionAdapter.class, SchedulerWorkerDirectoryAdapter.class})
public class OrchestrationSchedulerWorkerConfiguration {
}
