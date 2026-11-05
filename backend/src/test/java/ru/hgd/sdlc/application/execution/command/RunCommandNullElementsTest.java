package ru.hgd.sdlc.application.execution.command;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V12: null-элементы/значения в коллекциях запуска и расписания отклоняются
 * как 400 с JSON Pointer на элемент до immutable copy (иначе NPE → 500).
 */
class RunCommandNullElementsTest {

    private static CreateRunCommand runCommand(
            List<RunOutboundHookEntry> outboundHooks,
            List<String> repositoryAliases,
            Map<String, String> aliasMapping,
            Map<String, String> branchOverrides,
            List<UserFilePayload> userFiles,
            Map<String, String> externalGateBindings
    ) {
        return new CreateRunCommand(
                UUID.randomUUID(), "main", "flow", "request", "run_console", "isolated_attempt_sessions",
                "local", null, null, null, outboundHooks, false, null, null,
                repositoryAliases, aliasMapping, null, branchOverrides, null, false, null,
                userFiles, externalGateBindings
        );
    }

    @Test
    void nullElementInRepositoryAliasesRejectedWithIndex() {
        assertThatThrownBy(() -> runCommand(null, Arrays.asList("main", null), null, null, null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo("required");
                    assertThat(violation.path()).isEqualTo("/repository_aliases/1");
                });
    }

    @Test
    void nullElementInOutboundHooksRejectedWithIndex() {
        assertThatThrownBy(() -> runCommand(Arrays.asList(new RunOutboundHookEntry(UUID.randomUUID()), null),
                null, null, null, null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/outbound_hooks/1"));
    }

    @Test
    void nullValueInBranchOverridesRejectedWithKey() {
        Map<String, String> overrides = new LinkedHashMap<>();
        overrides.put("backend", null);
        assertThatThrownBy(() -> runCommand(null, null, null, overrides, null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo("required");
                    assertThat(violation.path()).isEqualTo("/repository_branch_overrides/backend");
                });
    }

    @Test
    void nullValueInAliasMappingRejectedWithKey() {
        Map<String, String> mapping = new LinkedHashMap<>();
        mapping.put("node/dir", null);
        assertThatThrownBy(() -> runCommand(null, null, mapping, null, null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        // сегмент экранируется по RFC 6901: '/' → ~1
                        assertThat(ex.getViolations().get(0).path())
                                .isEqualTo("/repository_alias_mapping/node~1dir"));
    }

    @Test
    void nullElementInUserFilesRejectedWithIndex() {
        assertThatThrownBy(() -> runCommand(null, null, null, null,
                Arrays.asList(new UserFilePayload("a.md", "aGk="), null), null))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/user_files/1"));
    }

    @Test
    void nullValueInExternalGateBindingsRejectedWithKey() {
        Map<String, String> bindings = new LinkedHashMap<>();
        bindings.put("review", null);
        assertThatThrownBy(() -> runCommand(null, null, null, null, null, bindings))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/external_gate_bindings/review"));
    }

    @Test
    void absentCollectionsDefaultToEmpty() {
        CreateRunCommand command = runCommand(null, null, null, null, null, null);
        assertThat(command.outboundHooks()).isEmpty();
        assertThat(command.repositoryAliases()).isEmpty();
        assertThat(command.repositoryAliasMapping()).isEmpty();
        assertThat(command.repositoryBranchOverrides()).isEmpty();
        assertThat(command.userFiles()).isEmpty();
        assertThat(command.externalGateBindings()).isEmpty();
    }

    private static CreateRunScheduleCommand scheduleCommand(
            List<String> repositoryAliases,
            Map<String, String> aliasMapping,
            Map<String, String> branchOverrides
    ) {
        return new CreateRunScheduleCommand(
                UUID.randomUUID(), "main", "flow", "request", "isolated_attempt_sessions", "local",
                null, null, null, List.of(), false, "0 0 * * * *", "UTC", "skip",
                repositoryAliases, aliasMapping, null, branchOverrides
        );
    }

    @Test
    void scheduleNullElementInAliasesRejectedWithIndex() {
        assertThatThrownBy(() -> scheduleCommand(Arrays.asList((String) null), null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.getViolations().get(0).code()).isEqualTo("required");
                    assertThat(ex.getViolations().get(0).path()).isEqualTo("/repository_aliases/0");
                });
    }

    @Test
    void scheduleNullValueInBranchOverridesRejectedWithKey() {
        Map<String, String> overrides = new LinkedHashMap<>();
        overrides.put("frontend", null);
        assertThatThrownBy(() -> scheduleCommand(null, null, overrides))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path())
                                .isEqualTo("/repository_branch_overrides/frontend"));
    }
}
