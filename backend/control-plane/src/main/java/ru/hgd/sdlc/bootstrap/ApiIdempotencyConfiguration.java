package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor;

@Import({IdempotencyAspect.class, IdempotencyInterceptor.class})
public class ApiIdempotencyConfiguration implements WebMvcConfigurer {
    private final IdempotencyInterceptor idempotencyInterceptor;

    public ApiIdempotencyConfiguration(IdempotencyInterceptor idempotencyInterceptor) {
        this.idempotencyInterceptor = idempotencyInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // The stray async dispatch guard must run before request validation.
        registry.addInterceptor(idempotencyInterceptor).addPathPatterns("/api/**").order(1);
    }
}
