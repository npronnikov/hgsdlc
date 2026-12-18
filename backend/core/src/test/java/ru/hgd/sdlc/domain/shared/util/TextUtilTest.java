package ru.hgd.sdlc.domain.shared.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TextUtilTest {

    @Test
    void singleLineLeavesAnOrdinaryValueAlone() {
        assertThat(TextUtil.singleLine(null)).isNull();
        assertThat(TextUtil.singleLine("")).isEqualTo("");
        assertThat(TextUtil.singleLine("alice")).isEqualTo("alice");
        assertThat(TextUtil.singleLine("логин с пробелами, \"кавычками\" и = знаками"))
                .isEqualTo("логин с пробелами, \"кавычками\" и = знаками");
    }

    @Test
    void singleLineWritesControlSignsDownInsteadOfLettingThemBreakTheLine() {
        assertThat(TextUtil.singleLine("a\nb\r\n c\td\u0000e\u0085f\u2028g\u2029h\u001b[31m"))
                .isEqualTo("a\\nb\\r\\n c\\td\\u0000e\\u0085f\\u2028g\\u2029h\\u001B[31m");
        // управляющий знак в самом начале и в самом конце значения
        assertThat(TextUtil.singleLine("\nfirst")).isEqualTo("\\nfirst");
        assertThat(TextUtil.singleLine("last\r")).isEqualTo("last\\r");
    }
}
