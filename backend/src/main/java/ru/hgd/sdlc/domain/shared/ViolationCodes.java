package ru.hgd.sdlc.domain.shared;

/**
 * Стабильные публичные коды правил валидации для структурированных нарушений
 * ({@link ValidationViolation#code()}). Клиент распознаёт правило по коду,
 * а не по английскому тексту сообщения. Новые коды добавляются только вместе
 * с переводом во frontend-форматтере; существующие не переименовываются.
 */
public final class ViolationCodes {
    public static final String REQUIRED = "required";
    public static final String MAX_LENGTH = "max_length";
    public static final String MAX_BYTES = "max_bytes";
    public static final String INVALID_TYPE = "invalid_type";
    public static final String INVALID_FORMAT = "invalid_format";
    public static final String INVALID_VALUE = "invalid_value";
    public static final String INVALID_TEXT = "invalid_text";
    public static final String REFERENCE_NOT_FOUND = "reference_not_found";
    public static final String DUPLICATE = "duplicate";
    public static final String VERSION_CONFLICT = "version_conflict";
    /** Фолбэк для правил без собственного кода: безопасный message без выдуманного path. */
    public static final String VALIDATION_FAILED = "validation_failed";

    private ViolationCodes() {
    }
}
