package ru.hgd.sdlc.eventstream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.adapters.http.sse.SseStreamHub;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.port.in.AssistantProposalEvents;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Locale;
import java.util.Properties;

/** Explicit Control Plane composition; the worker JAR does not include this module. */
@Configuration(proxyBeanMethods = false)
@Conditional(EventStreamConfiguration.ControlPlaneRole.class)
public class EventStreamConfiguration {
    enum Mode { LOCAL, CLUSTER }

    @Bean
    Mode eventStreamMode(Environment environment, DataSource dataSource) throws SQLException {
        String product;
        try (var connection = dataSource.getConnection()) {
            product = connection.getMetaData().getDatabaseProductName();
        }
        String role = role(environment);
        if ("standalone".equals(role) && ("H2".equals(product) || "PostgreSQL".equals(product))) {
            return Mode.LOCAL;
        }
        if ("api".equals(role) && "PostgreSQL".equals(product)) {
            return Mode.CLUSTER;
        }
        // Existing isolated API-role context/HTTP fixtures deliberately use H2 in one JVM.
        // This marker is only present on the test classpath, never in the supplied role JARs.
        if ("api".equals(role) && "H2".equals(product)
                && EventStreamConfiguration.class.getClassLoader().getResource("worker-execution-test-fixtures") != null) {
            return Mode.LOCAL;
        }
        throw new IllegalStateException("Unsupported event stream database for application role " + role + ": " + product);
    }

    @Bean(destroyMethod = "close")
    RunEventFeed runEventFeed(Mode mode,
            @Value("${hgsdlc.events.runs.queue-capacity:2048}") int queueCapacity,
            @Value("${hgsdlc.events.runs.batch-size:128}") int batchSize) {
        return new RunEventFeed(mode == Mode.LOCAL, queueCapacity, batchSize);
    }

    @Bean
    LocalRunEventReceiver localRunEventReceiver(RunEventFeed feed, Mode mode) {
        return new LocalRunEventReceiver(feed, mode == Mode.LOCAL);
    }

    @Bean
    AssistantEventBus assistantEventBus() {
        return new AssistantEventBus();
    }

    @Bean(destroyMethod = "close")
    AssistantNotificationFeed assistantNotificationFeed(AssistantEventBus bus, AssistantProposalEvents proposals,
            @Value("${hgsdlc.events.assistant.queue-capacity:512}") int queueCapacity) {
        return new AssistantNotificationFeed(bus, proposals, queueCapacity);
    }

    @Bean(destroyMethod = "close")
    PostgresNotificationReceiver postgresNotificationReceiver(Mode mode, DataSource applicationDataSource,
            DataSourceProperties properties, RunEventFeed runs, AssistantNotificationFeed assistant,
            ObjectMapper mapper,
            @Value("${hgsdlc.events.postgres.poll-millis:1000}") int pollMillis,
            @Value("${hgsdlc.events.postgres.network-timeout-millis:10000}") int networkTimeoutMillis,
            @Value("${hgsdlc.events.postgres.monitor-interval-seconds:10}") int monitorSeconds,
            @Value("${hgsdlc.events.postgres.queue-warning-threshold:0.1}") double threshold) {
        // Do not create a PostgreSQL connection or execute its SQL in the local mode.
        PostgresNotificationReceiver.ConnectionFactory connections = mode == Mode.CLUSTER
                ? dedicatedPostgresDataSource(applicationDataSource, properties)::getConnection
                : () -> { throw new IllegalStateException("Local event mode has no PostgreSQL listener"); };
        return new PostgresNotificationReceiver(connections, mapper, runs, assistant, mode == Mode.CLUSTER,
                pollMillis, networkTimeoutMillis, Duration.ofSeconds(monitorSeconds), threshold);
    }

    /** Use the effective credentials/driver settings without borrowing or returning a session to Hikari. */
    private static DriverManagerDataSource dedicatedPostgresDataSource(DataSource applicationDataSource,
            DataSourceProperties properties) {
        var dedicated = new DriverManagerDataSource();
        var driverProperties = new Properties();
        if (applicationDataSource instanceof HikariDataSource hikari && hikari.getJdbcUrl() != null) {
            dedicated.setUrl(hikari.getJdbcUrl());
            dedicated.setUsername(hikari.getUsername());
            dedicated.setPassword(hikari.getPassword());
            driverProperties.putAll(hikari.getDataSourceProperties());
        } else {
            dedicated.setUrl(properties.determineUrl());
            dedicated.setUsername(properties.determineUsername());
            dedicated.setPassword(properties.determinePassword());
        }
        dedicated.setDriverClassName("org.postgresql.Driver");
        driverProperties.putIfAbsent("connectTimeout", "5");
        driverProperties.putIfAbsent("tcpKeepAlive", "true");
        driverProperties.putIfAbsent("ApplicationName", "hgsdlc-event-listener");
        dedicated.setConnectionProperties(driverProperties);
        return dedicated;
    }

    @Bean(destroyMethod = "close")
    @Primary
    BoundedSseHub runSseHub(ObjectMapper mapper,
            @Value("${hgsdlc.events.sse.max-connections:256}") int maxConnections,
            @Value("${hgsdlc.events.sse.max-pending-frames:64}") int maxPendingFrames,
            @Value("${hgsdlc.events.sse.max-pending-bytes:2097152}") int maxPendingBytes,
            @Value("${hgsdlc.events.sse.max-frame-bytes:524288}") int maxFrameBytes,
            @Value("${hgsdlc.events.sse.snapshot-threads:4}") int snapshotThreads,
            @Value("${hgsdlc.events.sse.snapshot-queue-capacity:32}") int snapshotQueueCapacity,
            @Value("${hgsdlc.events.sse.send-stall-millis:30000}") int stallMillis) {
        return new BoundedSseHub(mapper, new BoundedSseHub.Limits(maxConnections, maxPendingFrames,
                maxPendingBytes, maxFrameBytes, snapshotThreads, snapshotQueueCapacity,
                Duration.ofMillis(SseStreamHub.HEARTBEAT_MILLIS), Duration.ofMillis(stallMillis)));
    }

    @Bean(destroyMethod = "close")
    BoundedSseHub assistantEventSseHub(ObjectMapper mapper,
            @Value("${hgsdlc.events.assistant.max-connections:128}") int maxConnections,
            @Value("${hgsdlc.events.sse.send-stall-millis:30000}") int stallMillis) {
        return new BoundedSseHub(mapper, new BoundedSseHub.Limits(maxConnections, 64, 2097152, 524288,
                1, 1, Duration.ofMillis(SseStreamHub.HEARTBEAT_MILLIS), Duration.ofMillis(stallMillis)), false);
    }

    @Bean
    MeterBinder eventStreamMetrics(RunEventFeed runs, AssistantNotificationFeed assistant,
            PostgresNotificationReceiver postgres, BoundedSseHub runSseHub,
            @Qualifier("assistantEventSseHub") BoundedSseHub assistantHub) {
        return registry -> {
            Gauge.builder("hgsdlc.events.runs.ready", runs, feed -> feed.state().ready() ? 1 : 0).register(registry);
            Gauge.builder("hgsdlc.events.runs.queue.size", runs, feed -> feed.diagnostics().queuedRunCount()).register(registry);
            FunctionCounter.builder("hgsdlc.events.runs.received", runs, feed -> feed.diagnostics().received()).register(registry);
            FunctionCounter.builder("hgsdlc.events.runs.coalesced", runs, feed -> feed.diagnostics().coalesced()).register(registry);
            FunctionCounter.builder("hgsdlc.events.runs.queue.overflows", runs, feed -> feed.diagnostics().overflows()).register(registry);
            FunctionCounter.builder("hgsdlc.events.runs.resyncs", runs, feed -> feed.diagnostics().resyncs()).register(registry);
            FunctionCounter.builder("hgsdlc.events.runs.projection.failures", runs, feed -> feed.diagnostics().projectionFailures()).register(registry);
            Gauge.builder("hgsdlc.events.assistant.queue.size", assistant, feed -> feed.diagnostics().queuedNotifications()).register(registry);
            FunctionCounter.builder("hgsdlc.events.assistant.queue.overflows", assistant, feed -> feed.diagnostics().overflows()).register(registry);
            FunctionCounter.builder("hgsdlc.events.assistant.resyncs", assistant, feed -> feed.diagnostics().resyncs()).register(registry);
            FunctionCounter.builder("hgsdlc.events.assistant.projection.failures", assistant, feed -> feed.diagnostics().projectionFailures()).register(registry);
            Gauge.builder("hgsdlc.events.postgres.connected", postgres, listener -> listener.diagnostics().connected() ? 1 : 0).register(registry);
            Gauge.builder("hgsdlc.events.postgres.queue.usage", postgres, listener -> listener.diagnostics().notificationQueueUsage()).register(registry);
            FunctionCounter.builder("hgsdlc.events.postgres.connections", postgres, listener -> listener.diagnostics().connections()).register(registry);
            FunctionCounter.builder("hgsdlc.events.postgres.disconnects", postgres, listener -> listener.diagnostics().disconnects()).register(registry);
            FunctionCounter.builder("hgsdlc.events.postgres.malformed", postgres, listener -> listener.diagnostics().malformed()).register(registry);
            bindHub(registry, runSseHub, "runs");
            bindHub(registry, assistantHub, "assistant");
        };
    }

    private static void bindHub(io.micrometer.core.instrument.MeterRegistry registry, BoundedSseHub hub, String stream) {
        Gauge.builder("hgsdlc.sse.connections", hub, value -> value.diagnostics().connections())
                .tag("stream", stream).register(registry);
        Gauge.builder("hgsdlc.sse.reserved.senders", hub, value -> value.diagnostics().reservedSenders())
                .tag("stream", stream).register(registry);
        Gauge.builder("hgsdlc.sse.queue.frames", hub, value -> value.diagnostics().pendingFrames())
                .tag("stream", stream).register(registry);
        Gauge.builder("hgsdlc.sse.queue.bytes", hub, value -> value.diagnostics().pendingBytes())
                .tag("stream", stream).register(registry);
        Gauge.builder("hgsdlc.sse.snapshots.queued", hub, value -> value.diagnostics().queuedSnapshots())
                .tag("stream", stream).register(registry);
        Gauge.builder("hgsdlc.sse.snapshots.active", hub, value -> value.diagnostics().activeSnapshots())
                .tag("stream", stream).register(registry);
        FunctionCounter.builder("hgsdlc.sse.connections.rejected", hub, value -> value.diagnostics().rejectedConnections())
                .tag("stream", stream).register(registry);
        FunctionCounter.builder("hgsdlc.sse.resyncs", hub, value -> value.diagnostics().resyncs())
                .tag("stream", stream).register(registry);
        FunctionCounter.builder("hgsdlc.sse.queue.overflows", hub, value -> value.diagnostics().queueOverflows())
                .tag("stream", stream).register(registry);
        FunctionCounter.builder("hgsdlc.sse.sends.stalled", hub, value -> value.diagnostics().stalledSends())
                .tag("stream", stream).register(registry);
        FunctionCounter.builder("hgsdlc.sse.sends.failed", hub, value -> value.diagnostics().sendFailures())
                .tag("stream", stream).register(registry);
        FunctionCounter.builder("hgsdlc.sse.snapshots.rejected", hub, value -> value.diagnostics().rejectedSnapshots())
                .tag("stream", stream).register(registry);
    }

    private static String role(Environment environment) {
        return environment.getProperty("hgsdlc.application.role", "standalone").trim().toLowerCase(Locale.ROOT);
    }

    static final class ControlPlaneRole implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String role = role(context.getEnvironment());
            return "api".equals(role) || "standalone".equals(role);
        }
    }
}
