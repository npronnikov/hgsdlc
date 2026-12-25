package ru.hgd.sdlc.scheduler;

import com.zaxxer.hikari.HikariDataSource;
import java.util.UUID;

class SchedulerRecoveryH2Test extends SchedulerRecoveryContracts {
    @Override HikariDataSource datasource() {
        var ds = new HikariDataSource();
        ds.setJdbcUrl("jdbc:h2:mem:scheduler-recovery-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUsername("sa");
        ds.setMaximumPoolSize(10);
        return ds;
    }
}
