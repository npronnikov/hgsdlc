package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.result.StepResult.Kind;
import ru.hgd.sdlc.application.execution.result.StepResult.TickBoundary;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome.ADVANCED;
import static ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome.PAUSED;
import static ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome.UNCHANGED;
import static ru.hgd.sdlc.application.execution.result.StepResult.TickBoundary.CONTINUE_IF_DISPATCHABLE;
import static ru.hgd.sdlc.application.execution.result.StepResult.TickBoundary.END_TICK;

class StepResultTest {
    private static final Map<Kind, Map<TickBoundary, Outcome>> VALID = Map.of(
            Kind.ROUTED, Map.of(CONTINUE_IF_DISPATCHABLE, ADVANCED),
            Kind.REVISITED, Map.of(CONTINUE_IF_DISPATCHABLE, ADVANCED),
            Kind.RETRY_QUEUED, Map.of(CONTINUE_IF_DISPATCHABLE, ADVANCED),
            Kind.FAILURE_RECORDED, Map.of(CONTINUE_IF_DISPATCHABLE, ADVANCED, END_TICK, PAUSED),
            Kind.GATE_DECISION_APPLIED, Map.of(CONTINUE_IF_DISPATCHABLE, ADVANCED),
            Kind.WAITING_FOR_GATE, Map.of(END_TICK, PAUSED),
            Kind.WAITING_EXTERNAL_GATE, Map.of(END_TICK, PAUSED),
            Kind.TERMINAL_HANDLED, Map.of(END_TICK, PAUSED),
            Kind.NO_CONFIRMED_ADVANCE, Map.of(END_TICK, UNCHANGED));

    static Stream<Arguments> resultMatrix() {
        return Arrays.stream(Kind.values()).flatMap(kind -> Arrays.stream(TickBoundary.values())
                .map(boundary -> Arguments.of(kind, boundary, VALID.get(kind).get(boundary))));
    }

    @ParameterizedTest
    @MethodSource("resultMatrix")
    void validatesEveryKindAndBoundaryAndMapsAcceptedResults(Kind kind, TickBoundary boundary, Outcome expected) {
        if (expected == null) {
            assertThrows(IllegalArgumentException.class, () -> new StepResult(kind, boundary));
            return;
        }
        StepResult result = new StepResult(kind, boundary);
        assertEquals(expected, RunStepService.toOutcome(result));
        assertEquals(expected != UNCHANGED, result.confirmedAdvance());
        assertEquals(result, StepResult.confirmed(true, result));
        assertEquals(StepResult.NO_CONFIRMED_ADVANCE, StepResult.confirmed(false, result));
        for (TickBoundary failureBoundary : TickBoundary.values()) {
            StepResult expectedWithBoundary = kind == Kind.FAILURE_RECORDED
                    ? new StepResult(kind, failureBoundary) : result;
            assertEquals(expectedWithBoundary, result.withFailureBoundary(failureBoundary));
        }
    }

    @Test
    void rejectsNullKindAndBoundary() {
        assertThrows(NullPointerException.class, () -> new StepResult(null, END_TICK));
        assertThrows(NullPointerException.class, () -> new StepResult(Kind.ROUTED, null));
        assertThrows(NullPointerException.class, () -> StepResult.confirmed(true, null));
    }

    @Test
    void namedResultsMatchTheirDeclaredKindAndDefaultBoundary() {
        assertEquals(new StepResult(Kind.ROUTED, CONTINUE_IF_DISPATCHABLE), StepResult.ROUTED);
        assertEquals(new StepResult(Kind.REVISITED, CONTINUE_IF_DISPATCHABLE), StepResult.REVISITED);
        assertEquals(new StepResult(Kind.RETRY_QUEUED, CONTINUE_IF_DISPATCHABLE), StepResult.RETRY_QUEUED);
        assertEquals(new StepResult(Kind.FAILURE_RECORDED, CONTINUE_IF_DISPATCHABLE), StepResult.FAILURE_RECORDED);
        assertEquals(new StepResult(Kind.GATE_DECISION_APPLIED, CONTINUE_IF_DISPATCHABLE), StepResult.GATE_DECISION_APPLIED);
        assertEquals(new StepResult(Kind.WAITING_FOR_GATE, END_TICK), StepResult.WAITING_FOR_GATE);
        assertEquals(new StepResult(Kind.WAITING_EXTERNAL_GATE, END_TICK), StepResult.WAITING_EXTERNAL_GATE);
        assertEquals(new StepResult(Kind.TERMINAL_HANDLED, END_TICK), StepResult.TERMINAL_HANDLED);
        assertEquals(new StepResult(Kind.NO_CONFIRMED_ADVANCE, END_TICK), StepResult.NO_CONFIRMED_ADVANCE);
    }
}
