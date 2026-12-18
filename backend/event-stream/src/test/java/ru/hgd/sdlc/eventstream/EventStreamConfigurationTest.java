package ru.hgd.sdlc.eventstream;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.mock.env.MockEnvironment;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EventStreamConfigurationTest {
    private final EventStreamConfiguration configuration = new EventStreamConfiguration();

    @Test
    void standaloneUsesLocalEventsForBothDatabasesAndApiUsesPostgresListener() throws SQLException {
        assertEquals(EventStreamConfiguration.Mode.LOCAL, configuration.eventStreamMode(environment("standalone"), dataSource("H2")));
        assertEquals(EventStreamConfiguration.Mode.LOCAL, configuration.eventStreamMode(environment("standalone"), dataSource("PostgreSQL")));
        assertEquals(EventStreamConfiguration.Mode.CLUSTER, configuration.eventStreamMode(environment("api"), dataSource("PostgreSQL")));
        assertThrows(IllegalStateException.class, () -> configuration.eventStreamMode(environment("api"), dataSource("H2")));
    }

    @Test
    void transportConfigurationIsNotLoadedInWorkerRole() {
        var context = mock(ConditionContext.class);
        when(context.getEnvironment()).thenReturn(environment("worker"));
        var condition = new EventStreamConfiguration.ControlPlaneRole();
        assertFalse(condition.matches(context, null));
        when(context.getEnvironment()).thenReturn(environment("standalone"));
        assertTrue(condition.matches(context, null));
        when(context.getEnvironment()).thenReturn(environment("api"));
        assertTrue(condition.matches(context, null));
    }

    private static MockEnvironment environment(String role) {
        return new MockEnvironment().withProperty("hgsdlc.application.role", role);
    }

    private static DataSource dataSource(String product) throws SQLException {
        var source = mock(DataSource.class);
        var connection = mock(Connection.class);
        var metadata = mock(DatabaseMetaData.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn(product);
        return source;
    }
}
