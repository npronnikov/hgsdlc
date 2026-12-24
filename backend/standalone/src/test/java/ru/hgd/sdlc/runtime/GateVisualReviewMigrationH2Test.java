package ru.hgd.sdlc.runtime;

import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

class GateVisualReviewMigrationH2Test extends GateVisualReviewMigrationContracts {
    @Override
    DriverManagerDataSource datasource() {
        return new DriverManagerDataSource("jdbc:h2:mem:gate-visual-upgrade-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }
}
