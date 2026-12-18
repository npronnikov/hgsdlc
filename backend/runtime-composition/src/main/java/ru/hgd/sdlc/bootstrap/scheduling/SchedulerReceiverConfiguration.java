package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;

@Configuration(proxyBeanMethods = false)
@Import({OrchestrationSchedulerWorkerConfiguration.class, SchedulerInvocationConfiguration.class})
@ConditionalOnProperty(name = "hgsdlc.scheduler.enabled", havingValue = "true")
public class SchedulerReceiverConfiguration {
    @Bean
    SchedulerTimingDefaults schedulerTimingDefaults() {
        return new SchedulerTimingDefaults(ExternalGateProperties.POLL_INTERVAL);
    }
}
