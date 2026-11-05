package ru.hgd.sdlc.application.shared.validation;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;

import java.util.ArrayList;
import java.util.List;

/**
 * Собирает структурированные нарушения в стабильном порядке входных полей и
 * индексов, ограничивая ответ разумным пределом: при достижении
 * {@link #MAX_VIOLATIONS} последующие нарушения не добавляются, а ответ
 * получает явный признак усечения (молчаливая потеря запрещена спекой).
 *
 * Порядок фиксированный: независимые правила вызываются в детерминированной
 * последовательности, collector сохраняет порядок добавления.
 */
public final class ViolationCollector {
    /** Предел диагностик на один ответ; при достижении ставится violations_truncated. */
    public static final int MAX_VIOLATIONS = 200;

    private final List<ValidationViolation> violations = new ArrayList<>();
    private boolean truncated;

    /** Добавляет нарушение либо помечает усечение, если достигнут лимит. */
    public void add(ValidationViolation violation) {
        if (violations.size() >= MAX_VIOLATIONS) {
            truncated = true;
            return;
        }
        violations.add(violation);
    }

    public boolean isEmpty() {
        return violations.isEmpty();
    }

    public boolean isTruncated() {
        return truncated;
    }

    public List<ValidationViolation> violations() {
        return List.copyOf(violations);
    }

    /** Бросает {@link ValidationException} с накопленными нарушениями, если они есть. */
    public void throwIfAny() {
        if (!violations.isEmpty()) {
            throw ValidationException.ofViolations(violations(), truncated);
        }
    }

    /** Строковые сообщения накопленных нарушений — для legacy details.errors. */
    public List<String> messages() {
        return violations.stream().map(ValidationViolation::message).toList();
    }
}
