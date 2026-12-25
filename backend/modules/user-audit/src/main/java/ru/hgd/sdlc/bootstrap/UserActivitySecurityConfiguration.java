package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.configuration.WebSecurityCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.security.web.firewall.CompositeRequestRejectedHandler;
import org.springframework.security.web.firewall.ObservationMarkingRequestRejectedHandler;
import ru.hgd.sdlc.adapters.http.auth.AuditorScopeFilter;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ApiRequestRejectedHandler;
import ru.hgd.sdlc.adapters.http.useractivity.AppLogStreamAccessFilter;
import ru.hgd.sdlc.adapters.http.useractivity.ContainerRejectionJournalValve;
import ru.hgd.sdlc.adapters.http.useractivity.RequestRejectedRecorder;
import ru.hgd.sdlc.application.authz.AuthorizationService;

/**
 * Фильтры журнала действий в security-цепочке. Собираются отдельно от {@code SecurityConfig}:
 * им нужен конкретный сервис авторизации, а конфигурация цепочки работает через порт авторизации
 * ({@code AuthorizeUseCase}). Импортируется только сборкой API ({@code ApiModuleConfiguration}):
 * {@code SecurityConfig} берёт оба фильтра по имени как необязательные, и в роли без журнала
 * (worker) их в цепочке нет.
 */
@Configuration(proxyBeanMethods = false)
public class UserActivitySecurityConfiguration {

    @Bean
    // Как в составе по умолчанию WebSecurity — метрика отклонённых запросов и ответ 400; между ними запись в журнал.
    // Ответ — в общем конверте API ошибок, а не стандартной страницей ошибки.
    public WebSecurityCustomizer requestRejectedHandler(ObjectProvider<AccessDeniedRecorder> accessDeniedRecorder,
                                                        ObjectProvider<ObservationRegistry> observationRegistry,
                                                        ObjectMapper objectMapper) {
        return web -> web.requestRejectedHandler(new CompositeRequestRejectedHandler(
                new ObservationMarkingRequestRejectedHandler(
                        observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP)),
                new RequestRejectedRecorder(accessDeniedRecorder.getIfAvailable()),
                new ApiRequestRejectedHandler(objectMapper)));
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    // Запросы, отклонённые контейнером до цепочки фильтров, видны только журналу доступа контейнера
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> containerRejectionJournal(
            ObjectProvider<AccessDeniedRecorder> accessDeniedRecorder) {
        return factory -> accessDeniedRecorder.ifAvailable(
                recorder -> factory.addEngineValves(new ContainerRejectionJournalValve(recorder)));
    }

    @Bean
    public AuditorScopeFilter auditorScopeFilter(ObjectMapper objectMapper,
                                                ObjectProvider<AccessDeniedRecorder> accessDeniedRecorder) {
        return new AuditorScopeFilter(objectMapper, accessDeniedRecorder.getIfAvailable());
    }

    @Bean
    public AppLogStreamAccessFilter appLogStreamAccessFilter(AuthorizationService authorization,
                                                             ObjectProvider<AccessDeniedRecorder> accessDeniedRecorder) {
        return new AppLogStreamAccessFilter(authorization, accessDeniedRecorder.getIfAvailable());
    }
}
