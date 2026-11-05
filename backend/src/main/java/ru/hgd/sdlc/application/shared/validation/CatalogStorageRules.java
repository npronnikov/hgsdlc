package ru.hgd.sdlc.application.shared.validation;

import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.util.List;

/**
 * Именованные ограничения хранения каталога (flow/skill/subagent) из матрицы
 * аудита V01–V04/V15. Проверяются фактически записываемые нормализованные
 * значения до repository.save, включая производный canonical name
 * ({@code id@version}) и U+0000 в сохраняемых строках. Лимиты соответствуют
 * действующим Liquibase-миграциям; нарушение не обрезает вход.
 */
public final class CatalogStorageRules {
    public static final int IDENTIFIER_MAX = 255;
    public static final int CANONICAL_NAME_MAX = 255;
    public static final int TITLE_MAX = 255;
    public static final int FLOW_DESCRIPTION_MAX = 1024;
    public static final int SKILL_DESCRIPTION_MAX = 1024;
    public static final int SUBAGENT_DESCRIPTION_MAX = 512;
    public static final int CODING_AGENT_MAX = 64;
    public static final int RISK_LEVEL_MAX = 32;
    public static final int TEAM_CODE_MAX = 128;
    public static final int SOURCE_REF_MAX = 128;
    public static final int FORKED_BY_MAX = 128;
    public static final int SOURCE_PATH_MAX = 512;
    public static final int FORKED_FROM_MAX = 255;
    public static final int TAG_CODE_MAX = 128;
    public static final int SKILL_FILE_PATH_MAX = 1024;
    public static final int NODE_ID_MAX = 255;
    public static final int EXTERNAL_GATE_ID_MAX = 160;
    public static final int ARTIFACT_PATH_MAX = 2048;

    private CatalogStorageRules() {
    }

    /**
     * Производный canonical name {@code identifier@version}: identifier может
     * помещаться в лимит, но итоговая строка — нет. Нарушение связывается с
     * полем identifier (его wire-путь), а не с выдуманным полем.
     */
    public static void canonicalName(ViolationCollector collector, String identifierPath,
                                     String identifier, String version) {
        if (identifier == null || version == null) {
            return;
        }
        String canonical = identifier + "@" + version;
        if (canonical.length() > CANONICAL_NAME_MAX) {
            collector.add(ValidationViolation.body(ViolationCodes.MAX_LENGTH, identifierPath,
                    identifier + "@" + version + " exceeds " + CANONICAL_NAME_MAX + " "
                            + StorageConstraints.UNIT_CHARACTERS + " limit for the resulting name",
                    java.util.Map.of("max", CANONICAL_NAME_MAX, "unit", StorageConstraints.UNIT_CHARACTERS)));
        }
    }

    /** Общие source/fork/team metadata для всех каталожных ресурсов (V04). */
    public static void sourceAndForkMetadata(ViolationCollector collector, String teamCode, String sourceRef,
                                             String sourcePath, String forkedFrom, String forkedBy) {
        text(collector, "/team_code", "team_code", teamCode, TEAM_CODE_MAX);
        text(collector, "/source_ref", "source_ref", sourceRef, SOURCE_REF_MAX);
        text(collector, "/source_path", "source_path", sourcePath, SOURCE_PATH_MAX);
        text(collector, "/forked_from", "forked_from", forkedFrom, FORKED_FROM_MAX);
        text(collector, "/forked_by", "forked_by", forkedBy, FORKED_BY_MAX);
    }

    /** Теги: код не длиннее 128, без U+0000; путь указывает индекс элемента. */
    public static void tags(ViolationCollector collector, List<String> tags) {
        if (tags == null) {
            return;
        }
        for (int i = 0; i < tags.size(); i++) {
            String tag = tags.get(i);
            String path = StorageConstraints.pointer("tags", String.valueOf(i));
            if (tag == null) {
                StorageConstraints.required(collector, ValidationViolation.Location.BODY, path, "tags[" + i + "]");
                continue;
            }
            text(collector, path, "tag", tag, TAG_CODE_MAX);
        }
    }

    /** length + U+0000 для одной сохраняемой строки. */
    public static void text(ViolationCollector collector, String path, String label, String value, int max) {
        StorageConstraints.maxLengthBody(collector, path, label, value, max);
        StorageConstraints.noNullCharacterBody(collector, path, label, value);
    }
}
