package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunLifecycleController;
import ru.hgd.sdlc.application.execution.OwnedRunCrashRecoveryTxService;
import ru.hgd.sdlc.application.execution.RunManualRetryTxService;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.service.OwnedRunCrashRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunManualRetry;
import ru.hgd.sdlc.application.execution.service.OwnedRunPublicationRetry;
import ru.hgd.sdlc.application.execution.service.RunCreationGuard;
import ru.hgd.sdlc.application.execution.service.WorkerRunControlService;
import ru.hgd.sdlc.application.execution.service.RunManualRetryPreparation;
import ru.hgd.sdlc.application.execution.support.RunResumePolicy;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
@Import({WorkerRunLifecycleController.class, WorkerRunControlService.class, OwnedRunCrashRecovery.class, OwnedRunCrashRecoveryTxService.class,
        RunCreationGuard.class, ExternalGateBindingService.class, RunResumePolicy.class,
        OwnedRunManualRetry.class, RunManualRetryPreparation.class, RunManualRetryTxService.class, RuntimeRetryProperties.class,
        OwnedRunPublicationRetry.class})
public class WorkerRunLifecycleConfiguration {
}
