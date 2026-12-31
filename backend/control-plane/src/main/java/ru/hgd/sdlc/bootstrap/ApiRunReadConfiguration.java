package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.external.ExternalRunQueryService;
import ru.hgd.sdlc.adapters.rest.external.ExternalRunReadController;
import ru.hgd.sdlc.adapters.rest.external.ExternalRunDataController;
import ru.hgd.sdlc.adapters.rest.runtime.FailureSnapshotController;
import ru.hgd.sdlc.adapters.rest.runtime.RunCancellationController;
import ru.hgd.sdlc.adapters.rest.runtime.RunContinuationController;
import ru.hgd.sdlc.adapters.rest.runtime.ArtifactDownloadResponse;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.service.RunLaunchParamsService;
import ru.hgd.sdlc.application.execution.service.RunReadQueryService;
import ru.hgd.sdlc.application.execution.service.RoutedRunContinuation;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({ApiRunEventConfiguration.class, ArtifactDownloadResponse.class, RuntimeController.class, ExternalRunReadController.class,
        ExternalRunDataController.class, ExternalRunQueryService.class, RunCancellationController.class, RunContinuationController.class,
        FailureSnapshotController.class, RunReadQueryService.class, RunLaunchParamsService.class, RoutedRunContinuation.class,
        RuntimeRetryProperties.class, WebhookPersistenceConfiguration.class, ApiRunCancellationConfiguration.class})
public class ApiRunReadConfiguration {
}
