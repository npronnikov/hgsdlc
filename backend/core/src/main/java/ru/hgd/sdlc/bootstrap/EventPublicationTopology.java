package ru.hgd.sdlc.bootstrap;

import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;

final class EventPublicationTopology {
    private EventPublicationTopology() {}

    static boolean splitPostgres(JdbcTemplate jdbc, Environment environment) {
        return ApplicationRole.read(environment) != ApplicationRole.STANDALONE
                && RuntimePersistenceDialect.from(jdbc) == RuntimePersistenceDialect.POSTGRESQL;
    }
}
