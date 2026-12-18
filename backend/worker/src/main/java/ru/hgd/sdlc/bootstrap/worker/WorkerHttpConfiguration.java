package ru.hgd.sdlc.bootstrap.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkJudgeLogController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkSourceController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerDebugContinuationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerFailureSnapshotController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpProtocolConfiguration;
import ru.hgd.sdlc.adapters.internal.worker.WorkerModelCatalogController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunLifecycleController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunOwnerDataController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceWriteController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerTakeoverController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerWorkspaceCleanupController;
import ru.hgd.sdlc.bootstrap.WorkerDrainConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerGateConversationConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerWakeHttpConfiguration;
import ru.hgd.sdlc.bootstrap.scheduler.WorkerSchedulerHttpConfiguration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Import({
        WorkerHttpProtocolConfiguration.class,
        WorkerSchedulerHttpConfiguration.class,
        WorkerRunAccess.class,
        WorkerRunWorkspaceReadController.class, WorkerRunWorkspaceWriteController.class,
        WorkerRunOwnerDataController.class, WorkerRunLifecycleController.class,
        WorkerGateContextController.class, WorkerGateConversationConfiguration.class,
        WorkerTakeoverController.class, WorkerDebugContinuationController.class,
        WorkerFailureSnapshotController.class,
        WorkerBenchmarkSourceController.class, WorkerBenchmarkJudgeLogController.class,
        WorkerAssistantConversationController.class, WorkerModelCatalogController.class,
        WorkerWorkspaceCleanupController.class,
        WorkerDrainConfiguration.class,
        WorkerWakeHttpConfiguration.class
})
public class WorkerHttpConfiguration {
}
