package ru.hgd.sdlc.adapters.persistence.useractivity;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Раскладка хеша строки: по каким колонкам считается хеш строки данной версии схемы записи.
 * Канонический текст начинается с версии раскладки, поэтому у каждой строки он свой. Новая
 * колонка в контракте — это новая версия схемы и новая раскладка: строки прежних версий
 * сверяются по прежней, и добавление колонки не превращает их в изменённые.
 * <p>
 * Строку неизвестной версии (её написал экземпляр новее этого) пишут по новейшей известной
 * раскладке — в ней есть все колонки, которые этот экземпляр знает. При сверке такой строки
 * раскладки перебираются от новейшей к старейшей: написана она могла быть любой из них. Не сошлась
 * ни одна — строка считается изменённой; поэтому раскладку новой версии добавляют вместе
 * с обновлением всех экземпляров, которые сверяют журнал.
 */
record UserActivityRowLayout(int version, List<String> columns) {

    static final UserActivityRowLayout VERSION_1 = new UserActivityRowLayout(1, List.of(
            "seq", "id", "occurred_at", "user_id", "username_snapshot", "event_type", "action",
            "entity_type", "entity_id", "entity_title_snapshot", "project_id", "result", "error_code",
            "ip", "user_agent", "http_method", "http_path", "request_id", "status_code", "on_behalf_of",
            "is_scheduled", "coalesce_count", "details_json", "session_id", "auth_method", "source_node",
            "error_message", "schema_version"));

    /** Раскладки этой сборки по возрастанию версии. */
    static final List<UserActivityRowLayout> BUILT_IN = List.of(VERSION_1);

    /** Раскладка, по которой сборка режет строки в таблицу и хеширует свои: новейшая из известных. */
    static final UserActivityRowLayout CURRENT = BUILT_IN.get(BUILT_IN.size() - 1);

    /** Колонки нескольких раскладок по порядку первого появления: ровно столько колонок читает сверка. */
    static List<String> columnsOf(List<UserActivityRowLayout> layouts) {
        LinkedHashSet<String> columns = new LinkedHashSet<>();
        for (UserActivityRowLayout layout : layouts) {
            columns.addAll(layout.columns());
        }
        return List.copyOf(columns);
    }

    /** Позиции колонок раскладки среди значений, стоящих в порядке колонок {@code of}. */
    int[] positions(List<String> of) {
        int[] positions = new int[columns.size()];
        for (int i = 0; i < positions.length; i++) {
            positions[i] = of.indexOf(columns.get(i));
        }
        return positions;
    }

    /** Значения колонок раскладки из значений, стоящих в порядке колонок {@code of} (см. {@link #positions}). */
    static List<String> pick(List<String> values, int[] positions) {
        List<String> fields = new ArrayList<>(positions.length);
        for (int position : positions) {
            fields.add(values.get(position));
        }
        return fields;
    }
}
