package ru.hgd.sdlc.application.auth;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Locale;
import java.util.regex.Pattern;

@Component
public class UserAccountPolicy {
    private static final int MAX_USERNAME_LENGTH = 64;
    private static final Pattern COMMIT_LOGIN = Pattern.compile("^[A-Za-z0-9]+(?:[._][A-Za-z0-9]+)*$");

    public String normalizeUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new ValidationException("Username is required");
        }
        String normalized = username.toLowerCase(Locale.ROOT);
        if (normalized.length() > MAX_USERNAME_LENGTH) {
            throw new ValidationException("Username must not exceed 64 characters");
        }
        if (BenchGatePolicyService.SYSTEM_USERNAME.equals(normalized)) {
            throw new ValidationException(
                    "Username 'benchmark-system' is reserved for the benchmark dispatcher");
        }
        if (!isValidCommitLogin(normalized)) {
            throw new ValidationException("Username must use 1-64 ASCII letters or digits with single dots or underscores between parts");
        }
        return normalized;
    }

    public boolean isValidCommitLogin(String username) {
        return username != null && username.length() <= MAX_USERNAME_LENGTH
                && COMMIT_LOGIN.matcher(username).matches();
    }

    public String normalizeDisplayName(String displayName) {
        if (displayName == null || displayName.isBlank()) {
            throw new ValidationException("Display name is required");
        }
        return displayName.trim();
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
