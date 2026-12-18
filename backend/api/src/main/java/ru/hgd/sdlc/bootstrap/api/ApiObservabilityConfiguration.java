package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.sse.AppLogEventStream;
import ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityHttpClient;
import ru.hgd.sdlc.application.applogs.config.AppLogsProperties;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.serverstate.service.WorkerLiveObservability;

@Import({WorkerObservabilityHttpClient.class, WorkerLiveObservability.class,
        AppLogEventStream.class, AppLogTailService.class, AppLogsProperties.class})
public class ApiObservabilityConfiguration {
}
