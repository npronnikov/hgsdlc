package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V10: Git-правила и длина веток проверяются до side effects запуска;
 * default main валиден, overrides адресуются по алиасу.
 */
class CreateRunValidatorBranchTest {

    private final CreateRunValidator validator = new CreateRunValidator();

    private static CreateRunCommand command(String targetBranch, String workBranch,
                                            Map<String, String> branchOverrides) {
        return new CreateRunCommand(
                UUID.randomUUID(), targetBranch, "flow", "request", "run_console",
                "isolated_attempt_sessions", "local", null, workBranch, null, List.of(), false,
                null, null, List.of(), Map.of(), null, branchOverrides, null, false, null,
                List.of(), Map.of()
        );
    }

    @Test
    void defaultMainAndCommonRefsAreAccepted() {
        assertThatCode(() -> validator.validateCreateRunCommand(command(null, null, null)))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validateCreateRunCommand(command("main", "run/123", null)))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validateCreateRunCommand(command("feature/TL-42_fix", null, null)))
                .doesNotThrowAnyException();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"feature/задача-42", "功能/修复", "feature/🚀"})
    void unicodeBranchesAreAccepted(String branch) {
        assertThatCode(() -> validator.validateCreateRunCommand(command(branch, "work/" + branch,
                Map.of("backend", branch)))).doesNotThrowAnyException();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"bad\u0001branch", "bad\u007fbranch"})
    void gitControlCharactersRemainInvalid(String branch) {
        assertThatThrownBy(() -> validator.validateCreateRunCommand(command(branch, null, null)))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void invalidRefIsRejectedWithFormatViolation() {
        assertThatThrownBy(() -> validator.validateCreateRunCommand(command("bad branch", null, null)))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo("invalid_format");
                    assertThat(violation.path()).isEqualTo("/target_branch");
                });
        // '..' и управляющие символы тоже отказ
        assertThatThrownBy(() -> validator.validateCreateRunCommand(command("a..b", null, null)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> validator.validateCreateRunCommand(command(null, "~-bad", null)))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/work_branch"));
    }

    @Test
    void branchOverLimitRejected() {
        assertThatThrownBy(() -> validator.validateCreateRunCommand(command("b".repeat(256), null, null)))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.getViolations().get(0).code()).isEqualTo("max_length");
                    assertThat(ex.getViolations().get(0).params().get("max")).isEqualTo(255);
                });
    }

    @Test
    void branchOverrideAddressedByAlias() {
        Map<String, String> overrides = new LinkedHashMap<>();
        overrides.put("backend", "ok");
        overrides.put("frontend", "not ok");
        assertThatThrownBy(() -> validator.validateCreateRunCommand(command("main", null, overrides)))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path())
                                .isEqualTo("/repository_branch_overrides/frontend"));
    }
}
