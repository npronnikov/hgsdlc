package ru.hgd.sdlc.application.auth;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Component
public class UserAccountPolicy {
    private static final int MAX_USERNAME_LENGTH = 64;
    private static final int MAX_DISPLAY_NAME_LENGTH = 255;
    private static final Pattern COMMIT_LOGIN = Pattern.compile("^[A-Za-z0-9]+(?:[._][A-Za-z0-9]+)*$");

    public String normalizeUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new ValidationException("Username is required");
        }
        if (username.length() > MAX_USERNAME_LENGTH) {
            throw new ValidationException("Username must not exceed 64 characters");
        }
        if (BenchGatePolicyService.SYSTEM_USERNAME.equalsIgnoreCase(username)) {
            throw new ValidationException(
                    "Username 'benchmark-system' is reserved for the benchmark dispatcher");
        }
        if (!isValidCommitLogin(username)) {
            throw new ValidationException("Username must use 1-64 ASCII letters or digits with single dots or underscores between parts");
        }
        return username.toLowerCase(Locale.ROOT);
    }

    public boolean isValidCommitLogin(String username) {
        return username != null && username.length() <= MAX_USERNAME_LENGTH
                && COMMIT_LOGIN.matcher(username).matches();
    }

    public String normalizeDisplayName(String displayName) {
        if (displayName == null || displayName.isBlank()) {
            throw new ValidationException("Display name is required");
        }
        String trimmed = displayName.trim();
        // V06: display_name хранится в varchar(255) — отклоняем до записи.
        if (trimmed.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new ValidationException("Display name must be at most " + MAX_DISPLAY_NAME_LENGTH + " characters",
                    List.of("Display name must be at most " + MAX_DISPLAY_NAME_LENGTH + " characters"),
                    List.of(ValidationViolation.body(ViolationCodes.MAX_LENGTH, "/display_name",
                            "display_name must be at most " + MAX_DISPLAY_NAME_LENGTH + " characters",
                            Map.of("max", MAX_DISPLAY_NAME_LENGTH, "unit", "characters"))),
                    false);
        }
        if (trimmed.indexOf('\u0000') >= 0) {
            throw new ValidationException("Display name must not contain the U+0000 character",
                    List.of("Display name must not contain the U+0000 character"),
                    List.of(ValidationViolation.body(ViolationCodes.INVALID_TEXT, "/display_name",
                            "display_name must not contain the U+0000 character")),
                    false);
        }
        return trimmed;
    }

    public void validatePassword(String password) {
        if (password == null || password.isBlank()) {
            throw new ValidationException("Password is required");
        }
        if (password.length() < 6) {
            throw new ValidationException("Password must be at least 6 characters");
        }
    }
}
