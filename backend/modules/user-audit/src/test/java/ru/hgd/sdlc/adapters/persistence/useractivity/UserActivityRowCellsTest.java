package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Ячейки строки — общий путь площадки, читателя топика и повтора выгрузки: текст в них хранимый. */
class UserActivityRowCellsTest {

    @Test
    void signsTheDatabaseDoesNotKeepAreRemovedFromEveryTextColumn() {
        UserActivityEvent event = new UserActivityEvent(1, UUID.randomUUID(), Instant.EPOCH, "alice", "Al\u0000ice",
                "LOGIN", "auth.\u0000login", "auth_session", "s\u0000-1", "Boss\u0000", null, "SUCCESS", "E\u00001",
                "203.0.113.42", "curl\u0000/8", "PO\u0000ST", "/lo\u0000gin", "r\u00001", 200, "api\u0000_key:x", false,
                1, Map.of("note", "a\u0000b"), "ses\u0000", "ses\u0000sion", "no\u0000de", "failed\u0000here");

        Object[] cells = UserActivityRowCells.of(event);

        List<String> texts = Arrays.stream(cells).map(cell -> cell == null ? null : String.valueOf(cell)).toList();
        assertThat(texts).doesNotContain("\u0000");
        assertThat(texts).contains("alice", "auth.login", "Boss", "E1", "curl/8", "POST", "/login", "r1", "failedhere",
                "node");
        // в JSON нулевой знак идёт escape-последовательностью, а jsonb её не принимает: знак убирается из values
        assertThat(texts.get(UserActivityRowCells.COLUMNS.indexOf("details_json")))
                .isEqualTo("{\"note\":\"ab\"}").doesNotContain("\u0000");
    }

    // колонка details не бывает пустой: событие без деталей записывается пустым объектом
    @Test
    void eventWithoutDetailsIsStoredWithAnEmptyJsonObject() {
        UserActivityEvent event = new UserActivityEvent(1, UUID.randomUUID(), Instant.EPOCH, "alice", "Alice", "LOGIN",
                "login", null, null, null, null, "SUCCESS", null, null, null, null, null, null, null, null, false,
                1, null, null, null, null, null);

        assertThat(UserActivityRowCells.details(event.details())).isEqualTo("{}");
        assertThat(Arrays.stream(UserActivityRowCells.of(event)).filter("{}"::equals)).hasSize(1);
    }

    @Test
    void cuttingToTheColumnKeepsNoHalfOfASurrogatePair() {
        UserActivityEvent event = new UserActivityEvent(1, UUID.randomUUID(), Instant.EPOCH, "alice", "Alice", "LOGIN",
                "login", null, null, "a".repeat(254) + "\uD83D\uDE00", null, "SUCCESS", null, null,
                "b".repeat(511) + "\uD83D\uDE00", null, null, null, null, null, false, 1, null, null, null, null, null);

        Object[] cells = UserActivityRowCells.of(event);

        // обрезанные по колонке тексты лягут в базу как есть: без половины пары
        assertThat((String) cells[UserActivityRowCells.COLUMNS.indexOf("entity_title_snapshot")])
                .hasSize(255).endsWith("\uFFFD").doesNotContain("\uD83D");
        assertThat((String) cells[UserActivityRowCells.COLUMNS.indexOf("user_agent")]).hasSize(512).endsWith("\uFFFD");
    }
}
