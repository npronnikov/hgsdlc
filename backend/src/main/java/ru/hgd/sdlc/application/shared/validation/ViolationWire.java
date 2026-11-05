package ru.hgd.sdlc.application.shared.validation;

import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Единое wire-представление нарушений для REST-ответов и read-only
 * validation-результатов (аддитивное поле {@code violations}).
 */
public final class ViolationWire {

    private ViolationWire() {
    }

    public static Map<String, Object> wire(ValidationViolation violation) {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("code", violation.code());
        wire.put("location", violation.location().wireName());
        wire.put("path", violation.path());
        wire.put("message", violation.message());
        if (!violation.params().isEmpty()) {
            wire.put("params", violation.params());
        }
        return wire;
    }

    public static List<Map<String, Object>> wire(List<ValidationViolation> violations) {
        return violations.stream().map(ViolationWire::wire).toList();
    }

    /**
     * Legacy-строковые ошибки (graph/reference/publication rules без своего
     * кода) проецируются как {@code validation_failed} с безопасным message и
     * без выдуманного path: путь пустой, текст сохраняется полностью.
     */
    public static List<ValidationViolation> projectLegacy(List<String> errors) {
        return errors.stream()
                .map(error -> ValidationViolation.body(ViolationCodes.VALIDATION_FAILED, "", error))
                .toList();
    }
}
