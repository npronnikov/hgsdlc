package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

public class SystemJobConfiguration {
    @Bean
    JobRegistry jobRegistry(ConfigurableApplicationContext context) {
        return new JobRegistry(context);
    }
}
