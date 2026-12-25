package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JournalTextTest {

    /** Из адреса остаётся узел: в пути и запросе внешней системы бывают проект, задание и токен. */
    @Test
    void addressLosesItsPathQueryAndFragmentButKeepsItsOrigin() {
        assertThat(JournalText.withoutUrlPaths(
                "connection failed: http://127.0.0.1:61741/job/team/job/gate-job/api/json?<redacted>"))
                .isEqualTo("connection failed: http://127.0.0.1:61741/\u2026");
        assertThat(JournalText.withoutUrlPaths("jdbc:postgresql://db:5432/audit?user=journal"))
                .isEqualTo("jdbc:postgresql://db:5432/\u2026");
        assertThat(JournalText.withoutUrlPaths("two hosts http://a.b/c and http://x.y:8443/d?e"))
                .isEqualTo("two hosts http://a.b/\u2026 and http://x.y:8443/\u2026");
        assertThat(JournalText.withoutUrlPaths("body read timeout: https://ci.example/job/1/api/json"))
                .isEqualTo("body read timeout: https://ci.example/\u2026");
    }

    /** Данные пользователя перед узлом — пароль или токен доступа в роли логина — не остаются в журнале. */
    @Test
    void userInfoOfAnAddressIsDroppedWithOrWithoutAPath() {
        assertThat(JournalText.withoutUrlPaths(
                "GET https://x-access-token:ghp_secretvalue@github.com/team/repo/ failed"))
                .isEqualTo("GET https://github.com/\u2026 failed");
        assertThat(JournalText.withoutUrlPaths("rejected by https://deploy:Sup3r-Secret-Pass@scm.example/x"))
                .isEqualTo("rejected by https://scm.example/\u2026");
        assertThat(JournalText.withoutUrlPaths("hook https://9f8e7d6c1b0a.token@hooks.example/t/abc answered 503"))
                .isEqualTo("hook https://hooks.example/\u2026 answered 503");
        // адрес без пути: путь убирать не из чего, данные пользователя всё равно убираются
        assertThat(JournalText.withoutUrlPaths("cannot connect to ssh://git@git.example"))
                .isEqualTo("cannot connect to ssh://git.example");
        // «собака» в пути — не данные пользователя
        assertThat(JournalText.withoutUrlPaths("see https://example.invalid/users/robin@team"))
                .isEqualTo("see https://example.invalid/\u2026");
        assertThat(JournalText.withoutUrlPaths("mailto:robin@example.invalid")).isEqualTo("mailto:robin@example.invalid");
    }

    @Test
    void textWithoutAnAddressPathIsNotTouched() {
        assertThat(JournalText.withoutUrlPaths(null)).isNull();
        assertThat(JournalText.withoutUrlPaths("")).isEmpty();
        // узел без пути и путь запроса продукта — не адрес внешней системы
        assertThat(JournalText.withoutUrlPaths("POST /api/v1/runs/42/cancel answered 409; see https://example.invalid"))
                .isEqualTo("POST /api/v1/runs/42/cancel answered 409; see https://example.invalid");
        assertThat(JournalText.withoutUrlPaths("Connection refused")).isEqualTo("Connection refused");
    }
}
