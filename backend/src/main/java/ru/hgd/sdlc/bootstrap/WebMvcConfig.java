package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import ru.hgd.sdlc.adapters.rest.StrayAsyncDispatchInterceptor;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {
    private final IdempotencyInterceptor idempotencyInterceptor;
    private final StrayAsyncDispatchInterceptor strayAsyncDispatchInterceptor;

    public WebMvcConfig(IdempotencyInterceptor idempotencyInterceptor,
                        StrayAsyncDispatchInterceptor strayAsyncDispatchInterceptor) {
        this.idempotencyInterceptor = idempotencyInterceptor;
        this.strayAsyncDispatchInterceptor = strayAsyncDispatchInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(strayAsyncDispatchInterceptor);
        registry.addInterceptor(idempotencyInterceptor).addPathPatterns("/api/**");
    }
}
