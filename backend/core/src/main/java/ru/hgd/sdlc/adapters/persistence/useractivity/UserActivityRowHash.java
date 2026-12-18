package ru.hgd.sdlc.adapters.persistence.useractivity;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Хеш строки журнала и отметки удалённой строки. Хеш считается от канонического текста полей
 * строки и хеша предыдущей строки цепочки: с ключом — HMAC-SHA256, без ключа — SHA-256.
 * <p>
 * Первый знак хеша называет способ, а у хеша с ключом за ним ещё два знака — отпечаток ключа
 * (первый байт его SHA-256): проверка берёт тот ключ из настройки, которым строка записана, и
 * отличает строку с неизвестным ключом от изменённой. Проверка различает строки, записанные до
 * задания ключа и после, поэтому ключ можно задать позже, не получив ложных тревог по старым
 * строкам; ключи из {@code chainPreviousKeys} сверяют строки, записанные до смены ключа.
 * <p>
 * Канонический текст строки начинается с версии раскладки — списка колонок, по которым считается
 * хеш у строки данной версии схемы ({@link UserActivityRowLayout}). Раскладка привязана к версии
 * схемы самой строки, поэтому колонка, добавленная в контракт позже, не меняет текст прежних строк.
 */
public final class UserActivityRowHash {

    /** HMAC-SHA256 с ключом. */
    static final char KEYED = 'H';
    /** SHA-256 без ключа. */
    static final char PLAIN = 'S';
    private static final char SEPARATOR = ':';
    private static final int HASH_LENGTH = 64;
    private static final int PLAIN_LENGTH = 66;
    private static final int KEYED_LENGTH = 68;
    private static final String HMAC = "HmacSHA256";
    private static final String SHA = "SHA-256";

    /** Ключ проверки с отпечатком, который хеш строки называет двумя знаками. */
    private record Key(byte[] secret, String fingerprint) {
    }

    /** null — запись идёт без ключа. */
    private final Key key;
    private final List<Key> previousKeys;
    /** Известные раскладки по возрастанию версии. */
    private final List<UserActivityRowLayout> layouts;
    /** Позиции колонок каждой раскладки среди колонок, в порядке которых запись подаёт поля строки. */
    private final int[][] writtenPositions;
    /** Позиции колонок каждой раскладки среди колонок, в порядке которых сверка подаёт поля прочитанной строки. */
    private final int[][] readPositions;

    public UserActivityRowHash(String key, List<String> previousKeys) {
        this(key, previousKeys, UserActivityRowLayout.BUILT_IN);
    }

    /** Ручная сборка (тесты): свой перечень раскладок — так проверяется строка, подписанная по прежней раскладке. */
    UserActivityRowHash(String key, List<String> previousKeys, List<UserActivityRowLayout> layouts) {
        this.key = keyOf(key);
        this.previousKeys = previousKeys == null ? List.of()
                : previousKeys.stream().map(UserActivityRowHash::keyOf).filter(Objects::nonNull).toList();
        this.layouts = layouts.stream().sorted(Comparator.comparingInt(UserActivityRowLayout::version)).toList();
        List<String> writtenColumns = this.layouts.get(this.layouts.size() - 1).columns();
        List<String> readColumns = UserActivityRowLayout.columnsOf(this.layouts);
        this.writtenPositions = this.layouts.stream().map(layout -> layout.positions(writtenColumns)).toArray(int[][]::new);
        this.readPositions = this.layouts.stream().map(layout -> layout.positions(readColumns)).toArray(int[][]::new);
    }

    /**
     * Хеш строки для записи — тем способом, который задан настройкой. Поля — в порядке колонок
     * новейшей раскладки; хеш считается по колонкам раскладки версии строки, а у строки неизвестной
     * версии — по новейшей.
     */
    public String row(int schemaVersion, List<String> fields, String prevHash) {
        int index = layouts.indexOf(writingLayout(schemaVersion));
        return sign(key) + SEPARATOR + digest(canonical(layouts.get(index).version(),
                UserActivityRowLayout.pick(fields, writtenPositions[index]), prevHash), key);
    }

    /** Хеш отметки удалённой строки: у первой строки цепочки предшественника нет — null входит в текст как отсутствие значения. */
    public String mark(long seq, String prevHash, String rowHash) {
        return sign(key) + SEPARATOR + digest(tagged(java.util.Arrays.asList(Long.toString(seq), prevHash, rowHash), "mark"), key);
    }

    /**
     * Хеш головы цепочки — тем же способом, что и строки: связывает хеш последнего элемента, его
     * номер и границу последней успешной проверки. Переписать голову без ключа нельзя.
     */
    public String head(String lastHash, Long lastSeq, Long verifiedSeq) {
        return sign(key) + SEPARATOR + digest(tagged(java.util.Arrays.asList(lastHash, number(lastSeq), number(verifiedSeq)), "head"), key);
    }

    public boolean verifiesHead(String lastHash, Long lastSeq, Long verifiedSeq, String stored) {
        return verifies(stored, tagged(java.util.Arrays.asList(lastHash, number(lastSeq), number(verifiedSeq)), "head"));
    }

    public String algorithm() {
        return key == null ? "sha256" : "hmac_sha256";
    }

    /** Задан ли ключ: без него хеш без ключа — норма, с ним — обход ключа выше первой строки, подписанной ключом. */
    public boolean keyed() {
        return key != null;
    }

    /** Хеш посчитан без ключа (способ — первый знак хеша). */
    public static boolean plain(String hash) {
        return hash != null && !hash.isEmpty() && hash.charAt(0) == PLAIN;
    }

    /**
     * Сходится ли хеш строки с её содержимым: раскладки её версии — от новейшей к старейшей,
     * ключом записи, затем прежними ключами. Поля — в порядке колонок всех известных раскладок.
     * Строку неизвестной версии сверяют по всем известным раскладкам: не сошлась ни одна — строка изменена.
     */
    public boolean verifiesRow(int schemaVersion, List<String> fields, String prevHash, String stored) {
        int newest = layouts.get(layouts.size() - 1).version();
        int ceiling = schemaVersion <= newest ? schemaVersion : newest;
        for (int i = layouts.size() - 1; i >= 0; i--) {
            if (layouts.get(i).version() <= ceiling
                    && verifies(stored, canonical(layouts.get(i).version(),
                            UserActivityRowLayout.pick(fields, readPositions[i]), prevHash))) {
                return true;
            }
        }
        return false;
    }

    /** Раскладка для записи: своей версии, если она известна, иначе — новейшая. */
    private UserActivityRowLayout writingLayout(int schemaVersion) {
        for (int i = layouts.size() - 1; i >= 0; i--) {
            if (layouts.get(i).version() == schemaVersion) {
                return layouts.get(i);
            }
        }
        return layouts.get(layouts.size() - 1);
    }

    public boolean verifiesMark(long seq, String prevHash, String rowHash, String stored) {
        return verifies(stored, tagged(java.util.Arrays.asList(Long.toString(seq), prevHash, rowHash), "mark"));
    }

    /** Хеш записан ключом, которого нет среди ключей проверки: сверить содержимое нечем. */
    public boolean unknownKey(String stored) {
        if (stored == null || stored.length() != KEYED_LENGTH || stored.charAt(0) != KEYED) {
            return false;
        }
        return keysWithFingerprint(stored.substring(1, 3)).isEmpty();
    }

    /**
     * Канонический текст строки: версия раскладки, затем поле за полем с длиной значения,
     * null — как отсутствие значения; в конце — хеш предыдущей строки.
     */
    static String canonical(int layoutVersion, List<String> fields, String prevHash) {
        StringBuilder text = new StringBuilder(512);
        text.append('v').append(layoutVersion).append('\n');
        fields(text, fields, prevHash);
        return text.toString();
    }

    private static String number(Long value) {
        return value == null ? null : Long.toString(value);
    }

    /**
     * Канонический текст отметки удалённой строки и головы цепочки: от раскладок они не зависят,
     * а последний элемент ({@code mark}, {@code head}) отличает их друг от друга и от строки.
     * Значение может отсутствовать: у первой строки цепочки нет предшественника, у головы, которой
     * ещё не двигали, пусто всё.
     */
    static String tagged(List<String> fields, String tag) {
        StringBuilder text = new StringBuilder(128);
        fields(text, fields, tag);
        return text.toString();
    }

    private static void fields(StringBuilder text, List<String> fields, String prevHash) {
        for (int i = 0; i < fields.size(); i++) {
            field(text, Integer.toString(i), fields.get(i));
        }
        field(text, "prev", prevHash);
    }

    /** Текст момента времени с точностью до микросекунд — ровно столько хранит база. */
    static String instant(Instant instant) {
        Instant micros = instant.truncatedTo(ChronoUnit.MICROS);
        return micros.getEpochSecond() + "." + micros.getLong(ChronoField.MICRO_OF_SECOND);
    }

    private boolean verifies(String stored, String canonical) {
        boolean plain = stored != null && stored.length() == PLAIN_LENGTH && stored.charAt(0) == PLAIN;
        boolean keyed = stored != null && stored.length() == KEYED_LENGTH && stored.charAt(0) == KEYED;
        if (!plain && !keyed) {
            return false;
        }
        int hashStart = plain ? 2 : 4;
        if (stored.charAt(hashStart - 1) != SEPARATOR) {
            return false;
        }
        byte[] expected;
        try {
            expected = HexFormat.of().parseHex(stored.substring(hashStart));
        } catch (IllegalArgumentException notHex) {
            return false;
        }
        if (plain) {
            return MessageDigest.isEqual(sha256(canonical), expected);
        }
        // строка называет ключ, которым записана: сверяем только им
        for (Key candidate : keysWithFingerprint(stored.substring(1, 3))) {
            if (MessageDigest.isEqual(hmac(canonical, candidate.secret()), expected)) {
                return true;
            }
        }
        return false;
    }

    /** Ключи проверки с данным отпечатком: у двух ключей отпечаток может совпасть — тогда пробуются оба. */
    private List<Key> keysWithFingerprint(String fingerprint) {
        List<Key> keys = new ArrayList<>(2);
        if (key != null && key.fingerprint().equals(fingerprint)) {
            keys.add(key);
        }
        for (Key previous : previousKeys) {
            if (previous.fingerprint().equals(fingerprint)) {
                keys.add(previous);
            }
        }
        return keys;
    }

    private static String sign(Key key) {
        return key == null ? String.valueOf(PLAIN) : String.valueOf(KEYED) + key.fingerprint();
    }

    private static String digest(String canonical, Key key) {
        return HexFormat.of().formatHex(key == null ? sha256(canonical) : hmac(canonical, key.secret()));
    }

    private static void field(StringBuilder text, String name, String value) {
        text.append(name).append('=');
        if (value == null) {
            text.append('~');
        } else {
            text.append(value.length()).append(':').append(value);
        }
        text.append('\n');
    }

    private static byte[] sha256(String canonical) {
        try {
            return MessageDigest.getInstance(SHA).digest(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static byte[] hmac(String canonical, byte[] secret) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret, HMAC));
            return mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }

    private static Key keyOf(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        byte[] secret = key.getBytes(StandardCharsets.UTF_8);
        // отпечаток ничего не говорит о ключе: один байт его хеша
        return new Key(secret, HexFormat.of().formatHex(sha256(secret)).substring(0, 2));
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance(SHA).digest(value);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
