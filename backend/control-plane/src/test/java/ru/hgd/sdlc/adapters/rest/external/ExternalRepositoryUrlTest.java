package ru.hgd.sdlc.adapters.rest.external;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ExternalRepositoryUrlTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "https://git.local/a/b.git", "git@git.local:a/b.git", "ssh://git@git.local:2222/a.git"
    })
    void acceptsRemote(String value) {
        assertEquals(value, ExternalRepositoryUrl.visible(value));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
        "https://u:secret@git.local/a", "https://user@git.local/a", "https://git.local/a?token=x",
        "https://git.local/a#secret", "file:///tmp/x", "/srv/git", "ssh://git:secret@host/a",
        "ssh://user@host/a", "ssh://git@host:65536/a", "https://git.local/../b", "https://git.local/a/../b",
        "git@git.local:a/../b", "git@git.local:a/..", "https://git.local/a%2Fb", "https:///a", "bad url"
    })
    void omitsUnsafeRemote(String value) {
        assertNull(ExternalRepositoryUrl.visible(value));
    }

    @Test
    void limitsUrlTo2048Characters() {
        String value = "https://git.local/";
        value += "a".repeat(2048 - value.length());
        assertEquals(value, ExternalRepositoryUrl.visible(value));
        assertNull(ExternalRepositoryUrl.visible(value + "a"));
    }
}
