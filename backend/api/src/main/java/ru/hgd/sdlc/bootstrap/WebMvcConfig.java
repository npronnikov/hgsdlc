package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import ru.hgd.sdlc.adapters.rest.StrayAsyncDispatchInterceptor;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {
    private final StrayAsyncDispatchInterceptor strayAsyncDispatchInterceptor;

    public WebMvcConfig(StrayAsyncDispatchInterceptor strayAsyncDispatchInterceptor) {
        this.strayAsyncDispatchInterceptor = strayAsyncDispatchInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(strayAsyncDispatchInterceptor);
    }
}
