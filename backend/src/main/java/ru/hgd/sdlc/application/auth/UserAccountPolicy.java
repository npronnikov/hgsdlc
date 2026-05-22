package ru.hgd.sdlc.application.auth;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Locale;

@Component
public class UserAccountPolicy {
    private static final int MAX_USERNAME_LENGTH = 128;

    public String normalizeUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new ValidationException("Username is required");
        }
        String normalized = username.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > MAX_USERNAME_LENGTH) {
            throw new ValidationException("Username must not exceed 128 characters");
        }
        if (BenchGatePolicyService.SYSTEM_USERNAME.equals(normalized)) {
            throw new ValidationException(
                    "Username 'benchmark-system' is reserved for the benchmark dispatcher");
        }
        return normalized;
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
