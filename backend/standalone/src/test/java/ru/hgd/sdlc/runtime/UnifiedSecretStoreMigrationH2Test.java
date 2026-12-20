package ru.hgd.sdlc.runtime;

import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

class UnifiedSecretStoreMigrationH2Test extends UnifiedSecretStoreMigrationContracts {
    @Override
    DriverManagerDataSource datasource() {
        return new DriverManagerDataSource("jdbc:h2:mem:secret-upgrade-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }
}
