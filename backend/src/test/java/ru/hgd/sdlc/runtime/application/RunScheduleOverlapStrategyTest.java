package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;

class RunScheduleOverlapStrategyTest {

    @Test
    void overlapStrategyFromApiValueRejectsUnknown() {
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> RunScheduleOverlapStrategy.fromApiValue("parallel_everything")
        );
    }
}
