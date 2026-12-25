package ru.hgd.sdlc.adapters.persistence.useractivity;

import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityText;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Ссылки события на сущности, которые оно называет, — обратный индекс поиска по идентификатору
 * ({@code audit.user_activity_event_refs}). Выводится только из самого события, без обращения
 * к базе: индекс не сообщает о сущности ничего, чего нет в строке журнала.
 * <p>
 * Индексируются объект события, проект, сессия и идентификаторы из {@code details} — значения под
 * ключами {@code id}, {@code …_id}, {@code …_ids}, {@code …_uuid}, {@code …_canonical_name}: тот же
 * состав имён, который точка захвата считает идентификатором. Тип сущности — имя ключа без суффикса;
 * {@code id} — тип объекта события. Разница «было и стало» под именем идентификатора называет оба
 * её значения. Просмотры списков по показанным записям не индексируются: {@code shown_ids},
 * {@code shown_lists} и {@code query} пропускаются — ссылок у такой записи сотни, и все они говорят
 * лишь, что список открыли.
 * <p>
 * Идентификатор — одно слово: маски ({@code [redacted]}, {@code [truncated]}), текст с пробелом
 * или управляющим знаком и значение длиннее колонки ссылкой не становятся.
 * <p>
 * Вывод детерминирован — тот же список при каждом вызове: ключи обходятся по именам, а не в порядке
 * реализации карты у точки захвата; первым идёт объект события, за ним проект и сессия.
 * Адаптер записи и заполнение истории ({@link UserActivityRefsBackfill}) выводят ссылки этим же
 * правилом — строка получает те же ссылки, записана ли она событием или восстановлена из базы.
 */
public final class UserActivityEventRefs {

    /** Тип ссылки {@code id}, когда тип объекта события не задан. */
    static final String DEFAULT_TYPE = "object";
    private static final int MAX_TYPE_LENGTH = 64;
    private static final int SESSION_LENGTH = 64;
    private static final char MASK_START = '[';
    private static final Set<String> SKIPPED_KEYS = Set.of("shown_ids", "shown_lists", "query");
    private static final String[] ID_SUFFIXES = {"_ids", "_id", "_uuid", "_canonical_name"};

    private UserActivityEventRefs() {
    }

    /** Ссылки события: без повторов, в устойчивом порядке, не более {@link #AuditJournalDefaults.Refs.MAX_REFS}. */
    public static List<Ref> of(UserActivityEvent event) {
        if (event == null) {
            return List.of();
        }
        Set<Ref> refs = new LinkedHashSet<>();
        String entityType = type(UserActivityRowCells.cell(event.entityType(), MAX_TYPE_LENGTH));
        // объект, сессия и тип — как они лежат в строке: обрезанными по колонке
        add(refs, entityType, UserActivityRowCells.cell(event.entityId(), AuditJournalDefaults.Refs.MAX_ID_LENGTH));
        add(refs, "project", event.projectId());
        add(refs, "auth_session", UserActivityRowCells.cell(event.sessionId(), SESSION_LENGTH));
        if (event.details() != null) {
            walk(event.details(), 1, entityType, refs);
        }
        return List.copyOf(refs);
    }

    /**
     * Является ли текст идентификатором целиком: не пуст, в пределах колонки, без пробелов,
     * управляющих знаков и без маски. Так решают и запись ссылки, и поиск: слово в поле поиска
     * ищется по индексу точно, фраза — только по колонкам строки.
     */
    public static boolean isIdentifier(String value) {
        if (value == null || value.isBlank() || value.length() > AuditJournalDefaults.Refs.MAX_ID_LENGTH || value.charAt(0) == MASK_START) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char sign = value.charAt(i);
            if (Character.isWhitespace(sign) || Character.isISOControl(sign)) {
                return false;
            }
        }
        return true;
    }

    /** Ссылка: тип сущности и её идентификатор текстом — как они лежат в таблице ссылок. */
    public record Ref(String entityType, String entityId) {
    }

    /** Обходит карту: ключи — по именам, чтобы вывод не зависел от реализации карты у точки захвата. */
    private static void walk(Map<?, ?> map, int depth, String eventType, Set<Ref> refs) {
        if (depth > AuditJournalDefaults.Refs.MAX_DEPTH) {
            return;
        }
        for (String key : sortedKeys(map)) {
            Object value = map.get(key);
            if (SKIPPED_KEYS.contains(key)) {
                continue;
            }
            String type = typeOf(key, eventType);
            if (type == null) {
                descend(value, depth, eventType, refs);
            } else if (value instanceof Map<?, ?> diff) {
                for (Object part : sortedValues(diff)) {
                    add(refs, type, part);
                }
            } else if (value instanceof List<?> list) {
                for (Object item : list) {
                    add(refs, type, item);
                }
            } else {
                add(refs, type, value);
            }
            if (refs.size() >= AuditJournalDefaults.Refs.MAX_REFS) {
                return;
            }
        }
    }

    /** Значение под обычным ключом: внутри map и списки могут называть идентификаторы — уровень глубже. */
    private static void descend(Object value, int depth, String eventType, Set<Ref> refs) {
        if (value instanceof Map<?, ?> nested) {
            walk(nested, depth + 1, eventType, refs);
        } else if (value instanceof List<?> list) {
            for (Object item : list) {
                if (refs.size() >= AuditJournalDefaults.Refs.MAX_REFS) {
                    return;
                }
                if (item instanceof Map<?, ?> nested) {
                    walk(nested, depth + 1, eventType, refs);
                }
            }
        }
    }

    /** Тип сущности по ключу: {@code xxx_id|xxx_ids|xxx_uuid|xxx_canonical_name} → {@code xxx}; {@code id} — тип объекта события; прочий ключ — null. */
    private static String typeOf(String key, String eventType) {
        String segment = key.substring(key.lastIndexOf('.') + 1);
        for (String suffix : ID_SUFFIXES) {
            if (segment.endsWith(suffix) && segment.length() > suffix.length()) {
                return type(segment.substring(0, segment.length() - suffix.length()));
            }
        }
        return "id".equals(segment) ? eventType == null ? DEFAULT_TYPE : eventType : null;
    }

    /** Тип — как в колонке: пустой и не уместившийся в неё не ссылаются (тип длиннее колонки отверг бы весь батч). */
    private static String type(String value) {
        return value == null || value.isBlank() || value.length() > MAX_TYPE_LENGTH ? null : value;
    }

    /** Добавляет ссылку, пока не достигнут предел; не идентификатор и значение под маской не добавляются. */
    private static void add(Set<Ref> refs, String entityType, Object value) {
        if (refs.size() >= AuditJournalDefaults.Refs.MAX_REFS || entityType == null) {
            return;
        }
        String id = identifier(value);
        if (id != null) {
            refs.add(new Ref(entityType, id));
        }
    }

    /** Идентификатор текстом или null: UUID и число — как записаны, строка — хранимым текстом. */
    private static String identifier(Object value) {
        if (value instanceof UUID uuid) {
            return uuid.toString();
        }
        if (value instanceof Number number) {
            return isIdentifier(number.toString()) ? number.toString() : null;
        }
        if (!(value instanceof String text)) {
            return null;
        }
        String storable = UserActivityText.storable(text);
        return isIdentifier(storable) ? storable : null;
    }

    private static List<String> sortedKeys(Map<?, ?> map) {
        List<String> keys = new ArrayList<>(map.size());
        for (Object key : map.keySet()) {
            if (key instanceof String name) {
                keys.add(name);
            }
        }
        Collections.sort(keys);
        return keys;
    }

    /** Значения карты в порядке имён ключей. */
    private static List<Object> sortedValues(Map<?, ?> map) {
        List<Object> values = new ArrayList<>(map.size());
        for (String key : sortedKeys(map)) {
            values.add(map.get(key));
        }
        return values;
    }
}
