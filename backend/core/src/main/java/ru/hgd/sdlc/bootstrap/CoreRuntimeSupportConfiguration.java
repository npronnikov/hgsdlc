package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.task.ThreadPoolTaskExecutorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultDiskSpaceAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultIdentityAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.SystemClockAdapter;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration
public class CoreRuntimeSupportConfiguration {
    @Bean
    public ClockPort clockPort() {
        return new SystemClockAdapter();
    }

    @Bean
    public IdentityPort identityPort() {
        return new DefaultIdentityAdapter();
    }

    @Bean
    public DiskSpacePort diskSpacePort() {
        return new DefaultDiskSpaceAdapter();
    }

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
