package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import ru.hgd.sdlc.adapters.rest.StrayAsyncDispatchInterceptor;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {
    private final StrayAsyncDispatchInterceptor strayAsyncDispatchInterceptor;
    // Журнал действий — необязательная зависимость: урезанные security-контексты тестов
    // не сканируют REST-пакет с перехватчиком
    private final UserActivityHttpInterceptor userActivityHttpInterceptor;

    public WebMvcConfig(StrayAsyncDispatchInterceptor strayAsyncDispatchInterceptor,
                        ObjectProvider<UserActivityHttpInterceptor> userActivityHttpInterceptor) {
        this.strayAsyncDispatchInterceptor = strayAsyncDispatchInterceptor;
        this.userActivityHttpInterceptor = userActivityHttpInterceptor.getIfAvailable();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(strayAsyncDispatchInterceptor);
        // До идемпотенции: журнал должен видеть и запросы, отклонённые за отсутствие Idempotency-Key.
        // Оба идут с order 0 и позже идемпотенции (order 1, ApiIdempotencyConfiguration).
        if (userActivityHttpInterceptor != null) {
            registry.addInterceptor(userActivityHttpInterceptor).addPathPatterns("/api/**");
        }
    }
}
