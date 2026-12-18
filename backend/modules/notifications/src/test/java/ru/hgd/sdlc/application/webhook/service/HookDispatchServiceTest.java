package ru.hgd.sdlc.application.webhook.service;

import org.springframework.jdbc.datasource.DriverManagerDataSource;
import javax.sql.DataSource;
import java.util.UUID;

class HookDispatchServiceTest extends NotificationDeliveryContracts {
    @Override DataSource database() {
        return new DriverManagerDataSource("jdbc:h2:mem:notification-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }
}
