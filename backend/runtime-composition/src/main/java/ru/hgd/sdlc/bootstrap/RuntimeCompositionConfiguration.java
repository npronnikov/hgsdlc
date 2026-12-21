package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.bootstrap.identity.IdentityAuthConfiguration;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobConfiguration;
import ru.hgd.sdlc.bootstrap.scheduling.SchedulerReceiverConfiguration;

@Configuration(proxyBeanMethods = false)
@Import({
        RuntimeSupportConfiguration.class,
        SystemJobConfiguration.class,
        SchedulerReceiverConfiguration.class,
        RuntimePersistenceConfiguration.class,
        ru.hgd.sdlc.bootstrap.analytics.WorkerMetricBindingsConfiguration.class,
        ru.hgd.sdlc.bootstrap.notifications.NotificationContextAdapter.class,
        ru.hgd.sdlc.bootstrap.notifications.OutboundRecordChangeBridge.class,
        GateReviewReadInvalidationConfiguration.class,
        BenchmarkOwnerReadQueriesConfiguration.class,
        ScmReadConfiguration.class,
        WorkerWriterFenceHealthIndicator.class,
        SecurityConfig.class,
        OidcAuthConfig.class,
        IdentityAuthConfiguration.class,
        BenchGatePolicyService.class,
        RunOwnerServicesConfiguration.class,
        GlobalExceptionHandler.class,
        ApiResponseBodyAdvice.class,
        AssistantNdjson.class,
        // Журнал действий: сторона записи, хранилище, контекст запроса и фильтры в цепочке безопасности
        UserActivityConfiguration.class,
        UserActivityPersistenceConfiguration.class,
        UserActivityStoreConfig.class,
        UserActivitySecurityConfiguration.class,
        UserActivityHttpConfiguration.class
})
public class RuntimeCompositionConfiguration {
}
