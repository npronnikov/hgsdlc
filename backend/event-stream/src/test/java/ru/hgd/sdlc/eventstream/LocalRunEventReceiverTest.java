package ru.hgd.sdlc.eventstream;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class LocalRunEventReceiverTest {
    @Test
    void deliversOnlyAfterCommitNotRollbackOrOutsideTransaction() throws Exception {
        var feed = new RunEventFeed(true, 8, 4);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(RunEventFeed.class, () -> feed);
            context.registerBean(LocalRunEventReceiver.class, () -> new LocalRunEventReceiver(feed, true));
            context.registerBean(TransactionalEventListenerFactory.class);
            context.refresh();
            var queue = new LinkedBlockingQueue<RunEventFeed.Batch>();
            try (var subscription = feed.subscribe(new RunEventFeed.Sink() {
                @Override public void onChanges(RunEventFeed.Batch batch) { queue.add(batch); }
                @Override public void onResync(ResyncReason reason, RunEventFeed.State state) { fail("Unexpected resync"); }
            })) {
                var dataSource = new DriverManagerDataSource("jdbc:h2:mem:local-events", "sa", "");
                var tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
                var event = new RunChangedEvent(1, UUID.randomUUID(), UUID.randomUUID(), 1,
                        Set.of(RunChangeKind.RUN_CHANGED), Instant.now());
                context.publishEvent(event);
                tx.executeWithoutResult(status -> {
                    context.publishEvent(event);
                    status.setRollbackOnly();
                });
                assertNull(queue.poll(100, TimeUnit.MILLISECONDS));
                tx.executeWithoutResult(status -> {
                    context.publishEvent(event);
                    assertTrue(queue.isEmpty());
                });
                var delivered = queue.poll(2, TimeUnit.SECONDS);
                assertNotNull(delivered);
                assertEquals(event, delivered.changes().getFirst());
            }
        } finally {
            feed.close();
        }
    }
}
