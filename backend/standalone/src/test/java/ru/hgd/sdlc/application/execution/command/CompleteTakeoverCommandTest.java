package ru.hgd.sdlc.application.execution.command;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;

class CompleteTakeoverCommandTest {

    @Test
    void defaultsNullCompletionModeToApproval() {
        CompleteTakeoverCommand command = new CompleteTakeoverCommand(null, null, null, false, null);

        Assertions.assertEquals(TakeoverCompletionMode.APPROVE_AND_CONTINUE, command.completionMode());
    }

    @Test
    void rejectsInvalidCompletionModeApiValue() {
        ValidationException exception = Assertions.assertThrows(
                ValidationException.class,
                () -> TakeoverCompletionMode.fromApiValue("invalid")
        );

        Assertions.assertEquals(
                "completion_mode must be one of: approve_and_continue, return_to_gate",
                exception.getMessage()
        );
    }
}
