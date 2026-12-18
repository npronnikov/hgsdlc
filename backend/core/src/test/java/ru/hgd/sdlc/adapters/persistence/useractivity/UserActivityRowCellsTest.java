package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;

import java.time.Instant;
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

        List<String> texts = UserActivityRowCells.texts(UserActivityRowCells.of(event, 7));

        assertThat(texts).doesNotContain("\u0000");
        assertThat(texts).contains("alice", "auth.login", "Boss", "E1", "curl/8", "POST", "/login", "r1", "failedhere",
                "node");
        // в JSON нулевой знак идёт escape-последовательностью — база хранит её без потерь
        assertThat(texts.get(UserActivityRowCells.READ_COLUMNS.indexOf("details_json")))
                .isEqualTo("{\"note\":\"a\\u0000b\"}").doesNotContain("\u0000");
    }

    @Test
    void cuttingToTheColumnKeepsNoHalfOfASurrogatePair() {
        UserActivityEvent event = new UserActivityEvent(1, UUID.randomUUID(), Instant.EPOCH, "alice", "Alice", "LOGIN",
                "login", null, null, "a".repeat(254) + "\uD83D\uDE00", null, "SUCCESS", null, null,
                "b".repeat(511) + "\uD83D\uDE00", null, null, null, null, null, false, 1, null, null, null, null, null);

        List<String> texts = UserActivityRowCells.texts(UserActivityRowCells.of(event, 1));

        // обрезанные по колонке тексты хешируются так же, как лягут в базу: без половины пары
        assertThat(texts.get(UserActivityRowCells.READ_COLUMNS.indexOf("entity_title_snapshot")))
                .hasSize(255).endsWith("\uFFFD").doesNotContain("\uD83D");
        assertThat(texts.get(UserActivityRowCells.READ_COLUMNS.indexOf("user_agent")))
                .hasSize(512).endsWith("\uFFFD");
    }
}
