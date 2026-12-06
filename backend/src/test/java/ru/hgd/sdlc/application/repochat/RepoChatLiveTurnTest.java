package ru.hgd.sdlc.application.repochat;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.repochat.service.RepoChatLiveTurn;
import ru.hgd.sdlc.application.repochat.service.RepoChatTurnEvent;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Буфер хода: повтор накопленных событий новому подписчику, отключение одного не мешает другим. */
class RepoChatLiveTurnTest {

    @Test
    void lateSubscriberGetsReplayThenLiveEvents() throws Exception {
        RepoChatLiveTurn turn = new RepoChatLiveTurn();
        turn.publish(RepoChatTurnEvent.message("Hel"));
        List<String> received = new ArrayList<>();
        RepoChatLiveTurn.Subscription subscription = turn.subscribe(event -> received.add(event.type() + ":" + event.text()));

        turn.publish(RepoChatTurnEvent.message("lo"));
        assertThat(subscription.await(Duration.ofMillis(10))).isFalse();
        turn.publish(RepoChatTurnEvent.done("end_turn"));

        assertThat(subscription.await(Duration.ofSeconds(1))).isTrue();
        assertThat(received).containsExactly("message:Hel", "message:lo", "done:null");
        assertThat(turn.finished()).isTrue();
    }

    @Test
    void disconnectedSubscriberDoesNotAffectTurnOrOthers() throws Exception {
        RepoChatLiveTurn turn = new RepoChatLiveTurn();
        RepoChatLiveTurn.Subscription gone = turn.subscribe(event -> {
            throw new IOException("client gone");
        });
        List<String> received = new ArrayList<>();
        RepoChatLiveTurn.Subscription alive = turn.subscribe(event -> received.add(event.type()));

        turn.publish(RepoChatTurnEvent.message("text"));
        // доставка идёт в потоке подписчика: сбой записи виден после его await
        assertThat(gone.await(Duration.ofMillis(10))).isTrue();
        assertThat(gone.clientGone()).isTrue();
        assertThat(turn.finished()).isFalse();

        turn.publish(RepoChatTurnEvent.error("REPO_CHAT_AGENT_FAILED", "boom"));
        assertThat(alive.await(Duration.ofSeconds(1))).isTrue();
        assertThat(received).containsExactly("message", "error");
    }

    @Test
    void publishDoesNotWaitForSlowSubscriber() throws Exception {
        RepoChatLiveTurn turn = new RepoChatLiveTurn();
        java.util.concurrent.CountDownLatch stuck = new java.util.concurrent.CountDownLatch(1);
        RepoChatLiveTurn.Subscription slow = turn.subscribe(event -> {
            try {
                stuck.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        Thread reader = new Thread(() -> {
            try {
                slow.await(Duration.ofSeconds(30));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        reader.start();
        try {
            // зависшая запись клиенту не держит поток агента: publish возвращается сразу
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                turn.publish(RepoChatTurnEvent.message("one"));
                turn.publish(RepoChatTurnEvent.message("two"));
                turn.publish(RepoChatTurnEvent.done("end_turn"));
            });
            assertThat(turn.finished()).isTrue();
        } finally {
            stuck.countDown();
            reader.join(5_000);
        }
    }

    @Test
    void subscriberAfterFinishGetsFullReplayAndClosesImmediately() throws Exception {
        RepoChatLiveTurn turn = new RepoChatLiveTurn();
        turn.publish(RepoChatTurnEvent.message("all"));
        turn.publish(RepoChatTurnEvent.done("end_turn"));
        turn.publish(RepoChatTurnEvent.message("ignored after terminal"));

        List<String> received = new ArrayList<>();
        RepoChatLiveTurn.Subscription subscription = turn.subscribe(event -> received.add(event.type()));

        assertThat(subscription.await(Duration.ofMillis(10))).isTrue();
        assertThat(received).containsExactly("message", "done");
    }

    @Test
    void consecutiveMessageChunksAreMergedInReplayButDeliveredLiveAsIs() throws Exception {
        RepoChatLiveTurn turn = new RepoChatLiveTurn();
        List<String> live = new ArrayList<>();
        RepoChatLiveTurn.Subscription subscription = turn.subscribe(event -> live.add(event.type() + ":" + event.text()));
        turn.publish(RepoChatTurnEvent.message("He"));
        turn.publish(RepoChatTurnEvent.message("llo"));
        turn.publish(RepoChatTurnEvent.toolCall("t1", "Read", "read", "pending"));
        turn.publish(RepoChatTurnEvent.message(" world"));
        turn.publish(RepoChatTurnEvent.message("!"));
        turn.publish(RepoChatTurnEvent.done("end_turn"));

        assertThat(subscription.await(Duration.ofSeconds(1))).isTrue();
        assertThat(live).containsExactly("message:He", "message:llo", "tool_call:null", "message: world",
                "message:!", "done:null");

        List<String> replay = new ArrayList<>();
        turn.subscribe(event -> replay.add(event.type() + ":" + event.text())).await(Duration.ofMillis(10));
        assertThat(replay).containsExactly("message:Hello", "tool_call:null", "message: world!", "done:null");
    }
}
