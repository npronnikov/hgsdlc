package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityRowHashTest {

    /** Значения всех колонок раскладки v1: первые семь — с null, переводом строки и специальными знаками. */
    private static final List<String> FIELDS = fields();

    private static List<String> fields() {
        List<String> fields = new ArrayList<>(java.util.Arrays.asList(
                "7", "3f2a", null, "line\n1=~", "true", "1.123456", null));
        for (int i = fields.size(); i < UserActivityRowLayout.VERSION_1.columns().size(); i++) {
            fields.add("value-" + i);
        }
        return java.util.Collections.unmodifiableList(fields);
    }

    @Test
    void plainHashBindsContentAndPreviousRow() {
        UserActivityRowHash plain = new UserActivityRowHash(null, null);

        String hash = plain.row(1, FIELDS, null);

        assertThat(hash).startsWith("S:").hasSize(66);
        assertThat(plain.verifiesRow(1, FIELDS, null, hash)).isTrue();
        assertThat(plain.verifiesRow(1, FIELDS, "H:" + "0".repeat(64), hash)).isFalse();
        List<String> changed = new ArrayList<>(FIELDS);
        changed.set(4, "false");
        assertThat(plain.verifiesRow(1, changed, null, hash)).isFalse();
        assertThat(plain.row(1, FIELDS, null)).isEqualTo(hash);
        assertThat(plain.row(1, FIELDS, hash)).isNotEqualTo(hash).startsWith("S:");
        assertThat(plain.algorithm()).isEqualTo("sha256");
    }

    @Test
    void nullAndTildeAreDifferentValues() {
        List<String> tilde = new ArrayList<>(FIELDS);
        tilde.set(2, "~");

        assertThat(UserActivityRowHash.canonical(1, tilde, null)).isNotEqualTo(UserActivityRowHash.canonical(1, FIELDS, null));
        // длина в тексте не даёт значению притвориться концом поля и началом следующего
        List<String> forged = new ArrayList<>(FIELDS);
        forged.set(3, "line\n1");
        forged.set(4, "~true");
        assertThat(UserActivityRowHash.canonical(1, forged, null)).isNotEqualTo(UserActivityRowHash.canonical(1, FIELDS, null));
    }

    @Test
    void keyedHashNeedsTheKey() {
        UserActivityRowHash keyed = new UserActivityRowHash("key-1", List.of());
        String hash = keyed.row(1, FIELDS, null);

        // способ и отпечаток ключа — перед хешем
        assertThat(hash).startsWith("H").hasSize(68).matches("H[0-9a-f]{2}:[0-9a-f]{64}");
        assertThat(keyed.algorithm()).isEqualTo("hmac_sha256");
        assertThat(keyed.verifiesRow(1, FIELDS, null, hash)).isTrue();
        assertThat(new UserActivityRowHash("key-2", List.of()).verifiesRow(1, FIELDS, null, hash)).isFalse();
        assertThat(new UserActivityRowHash(null, List.of()).verifiesRow(1, FIELDS, null, hash)).isFalse();
        // тот же ключ даёт тот же отпечаток, другой ключ — другой
        assertThat(new UserActivityRowHash("key-1", List.of()).row(1, FIELDS, null)).isEqualTo(hash);
        assertThat(new UserActivityRowHash("key-2", List.of()).row(1, FIELDS, null)).isNotEqualTo(hash);
        // хеш того же вида, пересчитанный без ключа, не проходит
        String forged = "H" + hash.substring(1, 3) + new UserActivityRowHash(null, null).row(1, FIELDS, null).substring(1);
        assertThat(keyed.verifiesRow(1, FIELDS, null, forged)).isFalse();
        assertThat(keyed.verifiesRow(1, FIELDS, null, "H00:" + hash.substring(4))).isFalse();
    }

    @Test
    void previousKeysKeepRowsWrittenBeforeRotationVerifiable() {
        String written = new UserActivityRowHash("key-1", List.of()).row(1, FIELDS, null);
        UserActivityRowHash rotated = new UserActivityRowHash("key-2", List.of("key-1"));

        assertThat(rotated.verifiesRow(1, FIELDS, null, written)).isTrue();
        assertThat(rotated.verifiesRow(1, FIELDS, null, rotated.row(1, FIELDS, null))).isTrue();
        // хеш называет ключ записи, поэтому строка с неизвестным ключом отличима от изменённой
        assertThat(rotated.unknownKey(written)).isFalse();
        assertThat(new UserActivityRowHash("key-2", List.of()).unknownKey(written)).isTrue();
        assertThat(rotated.unknownKey(rotated.row(1, FIELDS, null))).isFalse();
    }

    @Test
    void malformedHashesNeverVerify() {
        UserActivityRowHash noKeys = new UserActivityRowHash(null, List.of(" ", ""));

        // пустой и пробельный ключ — как отсутствие ключа
        assertThat(noKeys.algorithm()).isEqualTo("sha256");
        String plain = new UserActivityRowHash(null, null).row(1, FIELDS, null);
        assertThat(plain).startsWith("S:").hasSize(66);
        assertThat(noKeys.unknownKey(new UserActivityRowHash("key-1", List.of()).row(1, FIELDS, null))).isTrue();
        assertThat(noKeys.unknownKey(plain)).isFalse();
        assertThat(noKeys.unknownKey("H:")).isFalse();
        assertThat(noKeys.unknownKey("H00")).isFalse();
        assertThat(noKeys.unknownKey(null)).isFalse();
        // без разделителя способ не отделим от хеша
        assertThat(noKeys.verifiesRow(1, FIELDS, null, "S" + plain.substring(2))).isFalse();
        assertThat(noKeys.verifiesRow(1, FIELDS, null, "H:zz")).isFalse();
        assertThat(noKeys.verifiesRow(1, FIELDS, null, "X:" + "a".repeat(64))).isFalse();
        assertThat(noKeys.verifiesRow(1, FIELDS, null, "H:" + "a".repeat(63))).isFalse();
    }

    @Test
    void markBindsTheNumberAndBothHashesOfTheRemovedRow() {
        UserActivityRowHash hasher = new UserActivityRowHash("key-1", List.of());
        String prev = hasher.row(1, FIELDS, null);
        String row = hasher.row(1, FIELDS, prev);
        String mark = hasher.mark(42, prev, row);

        assertThat(mark).hasSize(68).startsWith(row.substring(0, 3));
        assertThat(hasher.verifiesMark(42, prev, row, mark)).isTrue();
        assertThat(hasher.verifiesMark(43, prev, row, mark)).isFalse();
        assertThat(hasher.verifiesMark(42, row, row, mark)).isFalse();
        assertThat(hasher.verifiesMark(42, prev, prev, mark)).isFalse();
        assertThat(new UserActivityRowHash("key-2", List.of()).verifiesMark(42, prev, row, mark)).isFalse();
    }

    /** Отметка первой строки цепочки: предшественника у неё нет — удаление очисткой не должно падать на null. */
    @Test
    void markOfTheFirstRowOfTheChainHasNoPredecessor() {
        UserActivityRowHash hasher = new UserActivityRowHash("key-1", List.of());
        String row = hasher.row(1, FIELDS, null);
        String mark = hasher.mark(1, null, row);

        assertThat(hasher.verifiesMark(1, null, row, mark)).isTrue();
        assertThat(hasher.verifiesMark(1, "S:" + "0".repeat(64), row, mark)).isFalse();
        assertThat(hasher.verifiesMark(1, null, row, hasher.mark(1, "S:" + "0".repeat(64), row))).isFalse();
    }

    @Test
    void instantIsTakenWithThePrecisionOfTheDatabase() {
        Instant nano = Instant.parse("2026-12-07T10:15:30.123456789Z");

        Instant micro = Instant.parse("2026-12-07T10:15:30.123456Z");
        assertThat(UserActivityRowHash.instant(nano)).isEqualTo(UserActivityRowHash.instant(micro))
                .isEqualTo(micro.getEpochSecond() + ".123456");
        Instant whole = Instant.parse("2026-12-07T10:15:30Z");
        assertThat(UserActivityRowHash.instant(whole)).isEqualTo(whole.getEpochSecond() + ".0");
        assertThat(UserActivityRowHash.instant(Instant.parse("1969-12-31T23:59:59.5Z"))).isEqualTo("-1.500000");
    }

    /**
     * Строка, подписанная по раскладке прежней версии, сверяется и после того, как контракт получил
     * новую колонку: хеш каждой строки считается по колонкам её собственной версии схемы.
     */
    @Test
    void rowHashedByAnEarlierLayoutStaysValidOnceTheContractGainsAColumn() {
        List<String> version2Columns = new ArrayList<>(UserActivityRowLayout.VERSION_1.columns());
        version2Columns.add("trace_id");
        List<UserActivityRowLayout> both = List.of(UserActivityRowLayout.VERSION_1, new UserActivityRowLayout(2, version2Columns));
        List<String> read = UserActivityRowLayout.columnsOf(both);
        UserActivityRowHash before = new UserActivityRowHash("key-1", List.of());
        UserActivityRowHash after = new UserActivityRowHash("key-1", List.of(), both);
        List<String> writtenBefore = fieldsOf(UserActivityRowLayout.VERSION_1.columns());
        List<String> readBefore = fieldsOf(read);
        List<String> readAfter = new ArrayList<>(readBefore);
        readAfter.set(read.indexOf("trace_id"), "t-1");

        String stored = before.row(1, writtenBefore, null);
        // обновлённый экземпляр читает строку со всеми известными колонками: новой колонки в старой строке нет
        assertThat(after.verifiesRow(1, readBefore, null, stored)).isTrue();
        // строка новой версии хешируется уже с новой колонкой
        String writtenAfter = after.row(2, readAfter, null);
        assertThat(after.verifiesRow(2, readAfter, null, writtenAfter)).isTrue();
        assertThat(after.verifiesRow(2, readBefore, null, writtenAfter)).isFalse();
        // строку неизвестной версии пишут по новейшей известной раскладке — обновлённый экземпляр её сверит
        assertThat(after.verifiesRow(7, readAfter, null, before.row(7, writtenBefore, null))).isTrue();
        // строку новой версии старый экземпляр по своей раскладке не сверит — и назовёт изменённой,
        // поэтому раскладку добавляют вместе с обновлением всех сверяющих экземпляров
        assertThat(before.verifiesRow(2, writtenBefore, null, writtenAfter)).isFalse();
        // канонический текст называет версию раскладки: тексты разных раскладок не совпадают
        assertThat(UserActivityRowHash.canonical(1, writtenBefore, null)).startsWith("v1\n")
                .isNotEqualTo(UserActivityRowHash.canonical(2, writtenBefore, null));
    }

    private static List<String> fieldsOf(List<String> columns) {
        List<String> fields = new ArrayList<>(columns.size());
        for (String column : columns) {
            fields.add(column + "=x");
        }
        return fields;
    }

    /** Колонки INSERT — те же и в том же порядке, из которых считается хеш: иначе хеш считался бы не с того, что лежит в базе. */
    @Test
    void insertFillsExactlyTheHashedColumnsAndTheTwoHashes() {
        String columns = JdbcUserActivityStore.INSERT_SQL.substring(JdbcUserActivityStore.INSERT_SQL.indexOf('(') + 1,
                JdbcUserActivityStore.INSERT_SQL.indexOf(')')).replaceAll("\\s+", "");
        List<String> inserted = List.of(columns.split(","));
        List<String> expected = new ArrayList<>(List.of(UserActivityRowCells.HASHED_COLUMNS));
        expected.add("prev_hash");
        expected.add("row_hash");

        assertThat(inserted).containsExactlyElementsOf(expected);
        String placeholders = JdbcUserActivityStore.INSERT_SQL.substring(JdbcUserActivityStore.INSERT_SQL.indexOf("VALUES") + 6,
                JdbcUserActivityStore.INSERT_SQL.indexOf(')', JdbcUserActivityStore.INSERT_SQL.indexOf("VALUES")));
        assertThat(placeholders.chars().filter(ch -> ch == '?').count()).isEqualTo(expected.size());
    }
}
