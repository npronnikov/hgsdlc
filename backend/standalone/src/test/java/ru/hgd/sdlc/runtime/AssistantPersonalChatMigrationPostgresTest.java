package ru.hgd.sdlc.runtime;

import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

@Testcontainers(disabledWithoutDocker = true)
class AssistantPersonalChatMigrationPostgresTest extends AssistantPersonalChatMigrationContracts {
    @Container
    static final PostgreSQLContainer<?> DATABASE = TestPostgres.database();

    @Override
    DriverManagerDataSource datasource() {
        return new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
    }
}
