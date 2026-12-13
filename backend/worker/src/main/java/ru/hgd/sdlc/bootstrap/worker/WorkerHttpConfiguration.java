package ru.hgd.sdlc.bootstrap.worker;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerFailureSnapshotController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpProtocolConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerBenchmarkReadConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerCatalogRepairConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerDebugContinuationConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerDrainConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerGateAskConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerObservabilityHttpConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerRunWorkspaceConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerRunLifecycleConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerTakeoverConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerWakeConfiguration;

@Configuration(proxyBeanMethods = false)
@Import({
        WorkerHttpProtocolConfiguration.class,
        WorkerObservabilityHttpConfiguration.class,
        WorkerRunWorkspaceConfiguration.class,
        WorkerGateAskConfiguration.class,
        WorkerRunLifecycleConfiguration.class,
        WorkerTakeoverConfiguration.class,
        WorkerDebugContinuationConfiguration.class,
        WorkerFailureSnapshotController.class,
        WorkerBenchmarkReadConfiguration.class,
        WorkerCatalogRepairConfiguration.class,
        WorkerDrainConfiguration.class,
        WorkerWakeConfiguration.class
})
public class WorkerHttpConfiguration {
}
