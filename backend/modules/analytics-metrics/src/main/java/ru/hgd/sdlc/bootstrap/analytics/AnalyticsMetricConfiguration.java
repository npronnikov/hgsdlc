package ru.hgd.sdlc.bootstrap.analytics;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.serverstate.ServerMetricSampleJpaRepository;
import ru.hgd.sdlc.adapters.persistence.serverstate.ServerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.serverstate.WorkerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerMetricBindings;

@Configuration(proxyBeanMethods = false)
public class AnalyticsMetricConfiguration {
    @Bean
    ServerMetricStore serverMetricStore(ServerMetricSampleJpaRepository legacy, JdbcTemplate jdbc,
            WorkerMetricBindings bindings) {
        return bindings.workerScoped() ? new WorkerMetricSampleRepositoryImpl(jdbc, bindings)
                : new ServerMetricSampleRepositoryImpl(legacy);
    }
}
