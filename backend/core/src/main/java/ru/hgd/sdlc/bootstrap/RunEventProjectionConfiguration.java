package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.RunEventProjectionQueryImpl;
import ru.hgd.sdlc.application.execution.port.in.RunEventProjectionQuery;

/** Imported by Control Plane; Worker only needs the transactional event publisher. */
@Configuration(proxyBeanMethods = false)
public class RunEventProjectionConfiguration {
    @Bean
    RunEventProjectionQuery runEventProjectionQuery(NamedParameterJdbcTemplate jdbc) {
        return new RunEventProjectionQueryImpl(jdbc);
    }
}
