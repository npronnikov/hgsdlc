package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.task.ThreadPoolTaskExecutorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.concurrent.ThreadPoolExecutor;

@Configuration
public class RuntimeExecutorConfig {
    /** Customize Boot's shared applicationTaskExecutor, preserving its MVC wiring and aliases. */
    @Bean
    public ThreadPoolTaskExecutorCustomizer runtimeExecutorCustomizer() {
        return executor -> {
            executor.setCorePoolSize(8);
            executor.setMaxPoolSize(8);
            executor.setQueueCapacity(500);
            executor.setThreadNamePrefix("runtime-");
            executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        };
    }
}
