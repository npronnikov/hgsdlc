package ru.hgd.sdlc.domain.shared;

import java.util.List;

public class ValidationException extends RuntimeException {
    private final List<String> errors;
    private final List<ValidationViolation> violations;
    private final boolean violationsTruncated;

    public ValidationException(String message) {
        this(message, null, null, false);
    }

    public ValidationException(String message, List<String> errors) {
        this(message, errors, null, false);
    }

    public ValidationException(String message,
                               List<String> errors,
                               List<ValidationViolation> violations,
                               boolean violationsTruncated) {
        super(message);
        this.errors = errors;
        this.violations = violations;
        this.violationsTruncated = violationsTruncated;
    }

    /**
     * Структурированные нарушения без legacy-списка: message — первая безопасная
     * причина (совместимо со старыми consumers), violations — полная проекция.
     */
    public static ValidationException ofViolations(List<ValidationViolation> violations, boolean truncated) {
        String message = violations == null || violations.isEmpty()
                ? "Validation failed"
                : violations.get(0).message();
        return new ValidationException(message, null, violations, truncated);
    }

    public List<String> getErrors() {
        return errors;
    }

    public List<ValidationViolation> getViolations() {
        return violations;
    }

    /** true, если коллекционер достиг лимита диагностик и часть нарушений опущена. */
    public boolean isViolationsTruncated() {
        return violationsTruncated;
    }
}
