package ru.hgd.sdlc.eventstream;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.model.AssistantWireEvent;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers(disabledWithoutDocker = true)
class PostgresNotificationReceiverTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void bothApiReplicasReceiveOnlyCommittedSignalsAndRecoverAfterListenerTermination() throws Exception {
        try (var first = reader("reader-first"); var second = reader("reader-second");
             var writer = connect("writer"); var admin = connect("admin")) {
            first.receiver.start();
            second.receiver.start();
            await().atMost(Duration.ofSeconds(10)).until(() -> first.feed.state().ready() && second.feed.state().ready());
            await().atMost(Duration.ofSeconds(5)).until(() -> !Double.isNaN(first.receiver.diagnostics().notificationQueueUsage()));
            assertIdleListener(admin, first.pid.get());
            assertIdleListener(admin, second.pid.get());

            UUID run = UUID.randomUUID(), project = UUID.randomUUID();
            writer.setAutoCommit(false);
            notify(writer, RunChangedEvent.CHANNEL, mapper.writeValueAsString(change(run, project, 1)));
            assertNull(first.changes.poll(150, TimeUnit.MILLISECONDS));
            assertNull(second.changes.poll(150, TimeUnit.MILLISECONDS));
            writer.rollback();
            assertNull(first.changes.poll(150, TimeUnit.MILLISECONDS));
            assertNull(second.changes.poll(150, TimeUnit.MILLISECONDS));

            var committed = change(run, project, 2);
            String payload = mapper.writeValueAsString(committed);
            assertTrue(payload.length() < 1024);
            assertEquals(Set.of("schemaVersion", "runId", "projectId", "revision", "changes", "occurredAt"),
                    mapper.readTree(payload).properties().stream()
                            .map(java.util.Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
            notify(writer, RunChangedEvent.CHANNEL, payload);
            writer.commit();
            assertEquals(committed, receive(first));
            assertEquals(committed, receive(second));

            var assistantChange = new AssistantChangedEvent(1, UUID.randomUUID(), UUID.randomUUID(), AssistantEventType.PROPOSAL);
            var wire = new AssistantEventBus.Event(AssistantEventType.PROPOSAL, "{\"id\":\"proposal\"}");
            for (var reader : new Reader[] {first, second}) {
                when(reader.assistantBus.hasSubscribers(assistantChange.ownerUserId())).thenReturn(true);
                when(reader.proposals.eventFor(assistantChange)).thenReturn(Optional.of(new AssistantWireEvent(wire.type(), wire.json())));
            }
            notify(writer, AssistantChangedEvent.CHANNEL, mapper.writeValueAsString(assistantChange));
            writer.commit();
            verify(first.assistantBus, timeout(2000)).publish(assistantChange.ownerUserId(), new AssistantWireEvent(wire.type(), wire.json()));
            verify(second.assistantBus, timeout(2000)).publish(assistantChange.ownerUserId(), new AssistantWireEvent(wire.type(), wire.json()));

            long generation = first.feed.state().generation();
            int oldPid = first.pid.get();
            try (var query = admin.prepareStatement("SELECT pg_terminate_backend(?)")) {
                query.setInt(1, oldPid);
                query.execute();
            }
            await().atMost(Duration.ofSeconds(10)).until(() -> first.receiver.diagnostics().connections() >= 2
                    && first.feed.state().ready() && first.feed.state().generation() > generation);
            assertNotEquals(oldPid, first.pid.get());
            assertTrue(first.receiver.diagnostics().disconnects() >= 1);
            var afterReconnect = change(run, project, 3);
            notify(writer, RunChangedEvent.CHANNEL, mapper.writeValueAsString(afterReconnect));
            writer.commit();
            assertEquals(afterReconnect, receive(first));
            assertEquals(afterReconnect, receive(second));

            long beforeMalformed = first.feed.state().generation();
            notify(writer, RunChangedEvent.CHANNEL, "{}");
            writer.commit();
            await().atMost(Duration.ofSeconds(5)).until(() -> first.feed.state().generation() > beforeMalformed);
            assertTrue(first.feed.state().ready());
            assertTrue(first.receiver.diagnostics().malformed() >= 1);
            var recovered = change(run, project, 4);
            notify(writer, RunChangedEvent.CHANNEL, mapper.writeValueAsString(recovered));
            writer.commit();
            assertEquals(recovered, receive(first));
            assertEquals(recovered, receive(second));
        }
    }

    /**
     * Дополнительный канал: слушатель узнаёт о каждой подписке — первой и после разрыва — и получает только
     * закоммиченные уведомления; уведомление чужого канала ленты Run и Assistant не перезапускает.
     */
    @Test
    void extraChannelDeliversCommittedNotificationsAndAnnouncesEverySubscription() throws Exception {
        var subscribed = new AtomicInteger();
        var payloads = new LinkedBlockingQueue<String>();
        try (var reader = reader("reader-extra"); var writer = connect("writer-extra"); var admin = connect("admin-extra")) {
            reader.receiver.addChannel("hgsdlc_extra_events_v1", new PostgresNotificationReceiver.ChannelListener() {
                @Override public void onNotification(String payload) { payloads.add(payload); }
                @Override public void onSubscribed() { subscribed.incrementAndGet(); }
            });
            reader.receiver.start();
            await().atMost(Duration.ofSeconds(10)).until(() -> reader.feed.state().ready());
            // LISTEN встал — слушатель перечитывает состояние вслед за подпиской
            assertEquals(1, subscribed.get());
            assertNull(payloads.poll(150, TimeUnit.MILLISECONDS));

            writer.setAutoCommit(false);
            notify(writer, "hgsdlc_extra_events_v1", "{\"schemaVersion\":1}");
            assertNull(payloads.poll(150, TimeUnit.MILLISECONDS));
            writer.rollback();
            assertNull(payloads.poll(150, TimeUnit.MILLISECONDS));

            // уведомление чужого канала не перезапускает ленту Run
            long generation = reader.feed.state().generation();
            notify(writer, "hgsdlc_extra_events_v1", "{\"schemaVersion\":1}");
            writer.commit();
            assertEquals("{\"schemaVersion\":1}", payloads.poll(3, TimeUnit.SECONDS));
            assertEquals(generation, reader.feed.state().generation());
            assertEquals(0, reader.receiver.diagnostics().malformed());

            try (var query = admin.prepareStatement("SELECT pg_terminate_backend(?)")) {
                query.setInt(1, reader.pid.get());
                query.execute();
            }
            await().atMost(Duration.ofSeconds(10)).until(() -> subscribed.get() >= 2
                    && reader.receiver.diagnostics().connections() >= 2);

            notify(writer, "hgsdlc_extra_events_v1", "{\"schemaVersion\":1}");
            writer.commit();
            assertNotNull(payloads.poll(3, TimeUnit.SECONDS));
        }
    }

    private Reader reader(String applicationName) {
        var feed = new RunEventFeed(false, 32, 8);
        var bus = mock(AssistantEventBus.class);
        var proposals = mock(AssistantProposalService.class);
        var assistant = new AssistantNotificationFeed(bus, proposals, 32);
        var pid = new AtomicInteger();
        var changes = new LinkedBlockingQueue<RunEventFeed.Batch>();
        var subscription = feed.subscribe(new RunEventFeed.Sink() {
            @Override public void onChanges(RunEventFeed.Batch batch) { changes.add(batch); }
            @Override public void onResync(ResyncReason reason, RunEventFeed.State state) { }
        });
        var receiver = new PostgresNotificationReceiver(() -> {
            var connection = connect(applicationName);
            pid.set(connection.unwrap(PGConnection.class).getBackendPID());
            return connection;
        }, mapper, feed, assistant, true, 100, 3000, Duration.ofMillis(200), 0.1);
        return new Reader(feed, assistant, receiver, changes, subscription, bus, proposals, pid);
    }

    private RunChangedEvent receive(Reader reader) throws InterruptedException {
        var batch = reader.changes.poll(3, TimeUnit.SECONDS);
        assertNotNull(batch);
        return batch.changes().getFirst();
    }

    private static void assertIdleListener(Connection admin, int pid) throws SQLException {
        try (var query = admin.prepareStatement("SELECT xact_start IS NULL FROM pg_stat_activity WHERE pid = ?")) {
            query.setInt(1, pid);
            try (var rows = query.executeQuery()) {
                // A short autocommit queue-usage query can briefly have a transaction.
                assertTrue(rows.next());
            }
        }
        await().atMost(Duration.ofSeconds(3)).until(() -> {
            try (var query = admin.prepareStatement("SELECT state = 'idle' AND xact_start IS NULL FROM pg_stat_activity WHERE pid = ?")) {
                query.setInt(1, pid);
                try (var rows = query.executeQuery()) {
                    return rows.next() && rows.getBoolean(1);
                }
            }
        });
    }

    private static Connection connect(String applicationName) throws SQLException {
        var properties = new Properties();
        properties.setProperty("user", DATABASE.getUsername());
        properties.setProperty("password", DATABASE.getPassword());
        properties.setProperty("ApplicationName", applicationName);
        return DriverManager.getConnection(DATABASE.getJdbcUrl(), properties);
    }

    private static void notify(Connection writer, String channel, String payload) throws SQLException {
        try (var statement = writer.prepareStatement("SELECT pg_notify(?, ?)")) {
            statement.setString(1, channel);
            statement.setString(2, payload);
            statement.execute();
        }
    }

    private static RunChangedEvent change(UUID run, UUID project, long revision) {
        return new RunChangedEvent(1, run, project, revision, Set.of(RunChangeKind.RUN_CHANGED), Instant.now());
    }

    private record Reader(RunEventFeed feed, AssistantNotificationFeed assistant, PostgresNotificationReceiver receiver,
                          LinkedBlockingQueue<RunEventFeed.Batch> changes, RunEventFeed.Subscription subscription,
                          AssistantEventBus assistantBus, AssistantProposalService proposals, AtomicInteger pid)
            implements AutoCloseable {
        @Override public void close() {
            receiver.close();
            subscription.close();
            assistant.close();
            feed.close();
        }
    }
}
