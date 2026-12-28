package ru.hgd.sdlc.adapters.rest.useractivity;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ActivitySearchFingerprintTest {

    /** Один и тот же текст даёт один и тот же отпечаток, другой текст — другой. */
    @Test
    void sameTextGivesTheSameFingerprintAndAnotherTextAnotherOne() {
        ActivitySearchFingerprint fingerprint = ActivitySearchFingerprint.processLocal();

        assertThat(fingerprint.of("alice")).hasSize(16).matches("[0-9a-f]{16}")
                .isEqualTo(fingerprint.of("alice"))
                .isNotEqualTo(fingerprint.of("bob"));
    }

    /** Ключ случаен: отпечатки разных ключей одного текста несравнимы. */
    @Test
    void everyFingerprintHasItsOwnRandomKey() {
        assertThat(ActivitySearchFingerprint.processLocal().of("alice"))
                .isNotEqualTo(ActivitySearchFingerprint.processLocal().of("alice"));
    }
}
