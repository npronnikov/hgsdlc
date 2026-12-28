package ru.hgd.sdlc.application.useractivity.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** База не хранит нулевой знак в тексте, а одиночный суррогат при записи превращается в другой знак. */
class UserActivityTextTest {

    @Test
    void nullAndCleanTextAreReturnedAsIs() {
        assertThat(UserActivityText.storable(null)).isNull();
        assertThat(UserActivityText.storable("")).isEmpty();
        String clean = "обычный текст, \uD83D\uDE00 пара на месте, перевод\nстроки тоже";
        assertThat(UserActivityText.storable(clean)).isSameAs(clean);
    }

    @Test
    void nullCharacterIsRemovedAndLoneSurrogateIsReplaced() {
        assertThat(UserActivityText.storable("a\u0000b\u0000")).isEqualTo("ab");
        assertThat(UserActivityText.storable("\u0000")).isEmpty();
        // половина пары — например, после обрезания по длине колонки
        assertThat(UserActivityText.storable("ab\uD83D")).isEqualTo("ab\uFFFD");
        assertThat(UserActivityText.storable("ab\uDE00")).isEqualTo("ab\uFFFD");
        // пара по-прежнему пара
        assertThat(UserActivityText.storable("ab\uD83D\uDE00cd")).isEqualTo("ab\uD83D\uDE00cd");
        // за высокой половиной идёт другая высокая: обе одиночные
        assertThat(UserActivityText.storable("\uD83D\uD83D\uDE00")).isEqualTo("\uFFFD\uD83D\uDE00");
    }
}
