package ru.hgd.sdlc.eventstream;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.model.AssistantWireEvent;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AssistantNotificationFeedTest {
    @Test
    void skipsUnobservedOwnersAndDisconnectsSubscribersOnOverflowInsteadOfLosingTheirState() throws Exception {
        var bus = new AssistantEventBus();
        var proposals = mock(AssistantProposalService.class);
        var owner = UUID.randomUUID();
        var other = UUID.randomUUID();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var disconnected = new CountDownLatch(1);
        var frames = new LinkedBlockingQueue<AssistantEventBus.Event>();
        var wire = new AssistantEventBus.Event(AssistantEventType.PROPOSAL, "{\"title\":\"proposal\"}");
        try (var feed = new AssistantNotificationFeed(bus, proposals, 1)) {
            var unobserved = event(other);
            feed.accept(unobserved);
            assertEquals(0, feed.diagnostics().queuedNotifications());
            verifyNoInteractions(proposals);
            bus.subscribe(owner, frames::add, disconnected::countDown);
            var first = event(owner);
            when(proposals.eventFor(first)).thenAnswer(call -> {
                entered.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
                return Optional.of(new AssistantWireEvent(wire.type(), wire.json()));
            });
            feed.accept(first);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            feed.accept(event(owner));
            feed.accept(event(owner));
            assertEquals(1L, feed.diagnostics().overflows());
            release.countDown();
            assertTrue(disconnected.await(2, TimeUnit.SECONDS));
            assertFalse(bus.hasSubscribers(owner));
            assertTrue(frames.isEmpty());

            var unsubscribe = bus.subscribe(owner, frames::add, () -> {});
            var next = event(owner);
            when(proposals.eventFor(next)).thenReturn(Optional.of(new AssistantWireEvent(wire.type(), wire.json())));
            feed.accept(next);
            assertEquals(wire, frames.poll(2, TimeUnit.SECONDS));
            unsubscribe.run();
            assertFalse(bus.hasSubscribers(owner));
        } finally {
            release.countDown();
        }
    }

    private static AssistantChangedEvent event(UUID owner) {
        return new AssistantChangedEvent(1, owner, UUID.randomUUID(), AssistantEventType.PROPOSAL);
    }
}
