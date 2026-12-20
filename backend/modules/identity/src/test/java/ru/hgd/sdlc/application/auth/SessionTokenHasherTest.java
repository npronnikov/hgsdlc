package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SessionTokenHasherTest {
    @Test
    void hashesExactUtf8TokenAsLowercaseHex() {
        String digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assertThat(SessionTokenHasher.hash("abc")).isEqualTo(digest);
        assertThat(SessionTokenHasher.hash("abc")).isEqualTo(digest);
        assertThat(SessionTokenHasher.hash("abc ")).isNotEqualTo(digest);
        assertThat(SessionTokenHasher.hash(" abc")).isNotEqualTo(digest);
        assertThat(SessionTokenHasher.hash("ABC")).isNotEqualTo(digest);
        assertThat(SessionTokenHasher.hash("токен"))
                .isEqualTo("506b357825809c1d52531b5d23e97042ff4c8fe5b0933470e9ff4f416a0a17f9");
    }
}
