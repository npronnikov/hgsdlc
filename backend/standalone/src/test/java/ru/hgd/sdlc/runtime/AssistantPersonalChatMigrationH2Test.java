package ru.hgd.sdlc.runtime;

import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

class AssistantPersonalChatMigrationH2Test extends AssistantPersonalChatMigrationContracts {
    @Override
    DriverManagerDataSource datasource() {
        return new DriverManagerDataSource("jdbc:h2:mem:assistant-personal-upgrade-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }
}
