package ru.hgd.sdlc.adapters.rest.repochat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.repochat.service.RepoChatLiveTurn;
import ru.hgd.sdlc.application.repochat.service.RepoChatTurnEvent;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RepoChatStreamPumpTest {
    private final RepoChatStreamPump pump = new RepoChatStreamPump(new ObjectMapper());

    @AfterEach
    void tearDown() {
        pump.shutdown();
    }

    @Test
    void rejectsStreamsOverLimitBeforeStartingTurnAndFreesSlotsWhenTurnEnds() throws Exception {
        RepoChatLiveTurn turn = new RepoChatLiveTurn();
        for (int i = 0; i < RepoChatStreamPump.MAX_STREAMS; i++) {
            pump.stream(() -> turn);
        }

        AtomicBoolean turnStarted = new AtomicBoolean();
        assertThatThrownBy(() -> pump.stream(() -> {
            turnStarted.set(true);
            return turn;
        })).isInstanceOf(CapacityUnavailableException.class);
        assertThat(turnStarted).isFalse();

        turn.publish(RepoChatTurnEvent.done("end_turn"));
        long deadline = System.currentTimeMillis() + 10_000;
        RepoChatLiveTurn next = new RepoChatLiveTurn();
        while (true) {
            try {
                pump.stream(() -> next);
                break;
            } catch (CapacityUnavailableException ex) {
                assertThat(System.currentTimeMillis()).isLessThan(deadline);
                Thread.sleep(20);
            }
        }
        next.publish(RepoChatTurnEvent.done("end_turn"));
    }

    @Test
    void failedTurnStartReleasesSlot() {
        for (int i = 0; i <= RepoChatStreamPump.MAX_STREAMS; i++) {
            assertThatThrownBy(() -> pump.stream(() -> {
                throw new ValidationException("message is required");
            })).isInstanceOf(ValidationException.class);
        }
    }
}
