package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import ru.hgd.sdlc.adapters.rest.auth.LoginFailureJournal;
import ru.hgd.sdlc.adapters.rest.useractivity.JournalUnavailableAdvice;
import ru.hgd.sdlc.adapters.rest.useractivity.ActivityDecisionBodyAdvice;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityController;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityRestMapper;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivitySettingsController;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsService;

/**
 * Чтение журнала и захват действий над HTTP: контроллеры журнала, перехватчик и совет тела,
 * запись входа, отклонённого до службы входа, и их сервисы. Импортируется
 * только ролью API (и standalone): у worker этих bean-ов нет.
 */
@Configuration(proxyBeanMethods = false)
@Import({JournalUnavailableAdvice.class, UserActivityHttpInterceptor.class, ActivityDecisionBodyAdvice.class,
        LoginFailureJournal.class, UserActivityRestMapper.class,
        UserActivityController.class,
        UserActivitySettingsController.class, UserActivitySettingsService.class, UserActivityQueryService.class})
public class UserActivityRestConfiguration {

    /**
     * Перехватчик встаёт в цепочку самим модулем: контрольной плоскости не нужно знать его класс.
     * Первым (до идемпотенции, order 1): журнал видит и запросы, отклонённые за отсутствие Idempotency-Key.
     * Последним — отметка «запрос дошёл до контроллера»: успех без неё действием не записывается.
     */
    @Bean
    public WebMvcConfigurer userActivityInterceptorRegistration(UserActivityHttpInterceptor interceptor) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(interceptor).addPathPatterns("/api/**");
                registry.addInterceptor(UserActivityHttpInterceptor.HANDLER_REACHED).addPathPatterns("/api/**")
                        .order(Ordered.LOWEST_PRECEDENCE);
            }
        };
    }
}
