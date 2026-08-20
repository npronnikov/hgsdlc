package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

class CreateRunValidatorTest {

    @Test
    void runEntityGateModeFieldIsMapped() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .build();
        Assertions.assertEquals(RunGateMode.REQUIRE_ALL_GATES, run.getGateMode());
    }

    @Test
    void resolveGateModeDefaultsToRequireAll() {
        CreateRunValidator validator = new CreateRunValidator();
        Assertions.assertEquals(RunGateMode.REQUIRE_ALL_GATES, validator.resolveGateMode(null));
    }

    @Test
    void resolveGateModeParsesRequirePoOnly() {
        CreateRunValidator validator = new CreateRunValidator();
        Assertions.assertEquals(RunGateMode.REQUIRE_PO_GATES_ONLY, validator.resolveGateMode("require_po_gates_only"));
    }

    @Test
    void resolveGateModeRejectsUnknown() {
        CreateRunValidator validator = new CreateRunValidator();
        Assertions.assertThrows(ValidationException.class, () -> validator.resolveGateMode("invalid_mode"));
    }

    @Test
    void resolvePublishModeAcceptsDirectPush() {
        CreateRunValidator validator = new CreateRunValidator();
        Assertions.assertEquals(RunPublishMode.DIRECT_PUSH, validator.resolvePublishMode("direct_push"));
    }

    @Test
    void resolveWorkBranchDefaultsToRunPrefixWithoutDebugMode() {
        CreateRunValidator validator = new CreateRunValidator();
        UUID runId = UUID.randomUUID();
        Assertions.assertEquals("run/" + runId, validator.resolveWorkBranch(runId, null, "main", false));
    }

    @Test
    void resolveWorkBranchDefaultsToDebugPrefixInDebugMode() {
        CreateRunValidator validator = new CreateRunValidator();
        UUID runId = UUID.randomUUID();
        Assertions.assertEquals("debug/" + runId, validator.resolveWorkBranch(runId, null, "main", true));
    }

    @Test
    void resolveWorkBranchIgnoresExplicitBranchInDebugMode() {
        CreateRunValidator validator = new CreateRunValidator();
        UUID runId = UUID.randomUUID();
        Assertions.assertEquals(
                "debug/" + runId,
                validator.resolveWorkBranch(runId, "release/evil", "main", true)
        );
    }

    @Test
    void resolvePublishModeRejectsUnknownModeWithUpdatedMessage() {
        CreateRunValidator validator = new CreateRunValidator();
        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> validator.resolvePublishMode("merge")
        );
        Assertions.assertEquals("publish_mode must be local, branch, direct_push or pr", ex.getMessage());
    }

    @Test
    void validateCreateRunAllowsMissingTargetBranch() {
        CreateRunValidator validator = new CreateRunValidator();

        Assertions.assertDoesNotThrow(() -> validator.validateCreateRunCommand(new CreateRunCommand(
                UUID.randomUUID(),
                null,
                "flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                false
        )));
    }
}
