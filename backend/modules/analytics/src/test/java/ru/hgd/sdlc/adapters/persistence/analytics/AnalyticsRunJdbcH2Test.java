package ru.hgd.sdlc.adapters.persistence.analytics;

import org.springframework.jdbc.datasource.DriverManagerDataSource;
import javax.sql.DataSource;
import java.util.UUID;

class AnalyticsRunJdbcH2Test extends AnalyticsRunJdbcContracts {
    @Override DataSource database() {
        return new DriverManagerDataSource("jdbc:h2:mem:analytics-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }
}
