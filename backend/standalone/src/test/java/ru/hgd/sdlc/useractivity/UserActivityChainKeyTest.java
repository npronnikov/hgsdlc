package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ключ цепочки: с ним хеш строки и отметки — HMAC, и пересчитать их без ключа нельзя. Без ключа —
 * SHA-256. Первый знак хеша называет способ, поэтому ключ можно задать после того, как журнал
 * уже ведётся, и сменить его: прежний ключ вносят в прежние ключи, и старые строки сверяются.
 */
class UserActivityChainKeyTest {

    @Test
    void keyedHashesVerifyOnlyWithAConfiguredKey() throws Exception {
        try (JournalStores.Fresh fresh = JournalStores.freshH2("key-1", List.of())) {
            fresh.store().append(List.of(event("alice"), event("bob")));

            assertThat(fresh.jdbc().queryForList("SELECT row_hash FROM user_activity_events ORDER BY seq", String.class))
                    .hasSize(2).allSatisfy(hash -> assertThat(hash).startsWith("H").hasSize(68));
            UserActivityIntegrityReport report = fresh.chain().verify();
            assertThat(report.intact()).as(report.toString()).isTrue();
            assertThat(report.algorithm()).isEqualTo("hmac_sha256");
            assertThat(report.verifiedRows()).isEqualTo(2);

            // тот же журнал без ключа: строки на месте, но сверить их нечем
            JournalStores.Fresh withoutKey = fresh.withKeys(null, List.of());
            UserActivityIntegrityReport blind = withoutKey.chain().verify();
            assertThat(blind.intact()).isFalse();
            assertThat(blind.problems()).extracting(UserActivityIntegrityReport.Problem::kind).containsOnly("unverifiable");

            // ключ сменили, а прежний не сохранили
            assertThat(fresh.withKeys("key-2", List.of()).chain().verify().problems())
                    .extracting(UserActivityIntegrityReport.Problem::kind).containsOnly("unverifiable");

            // прежний ключ в списке прежних: старые строки сверяются, новые пишутся уже новым ключом
            JournalStores.Fresh rotated = fresh.withKeys("key-2", List.of("key-1"));
            rotated.store().append(List.of(event("carol")));
            UserActivityIntegrityReport afterRotation = rotated.chain().verify();
            assertThat(afterRotation.intact()).as(afterRotation.toString()).isTrue();
            assertThat(afterRotation.verifiedRows()).isEqualTo(3);

            // изменение строки без ключа замечается
            fresh.jdbc().update("UPDATE user_activity_events SET user_id = 'mallory' WHERE user_id = 'bob'");
            assertThat(rotated.chain().verify().problems())
                    .extracting(UserActivityIntegrityReport.Problem::kind).containsExactly("modified");
        }
    }

    @Test
    void plainHashesStayValidAfterAKeyIsSet() throws Exception {
        try (JournalStores.Fresh fresh = JournalStores.freshH2(null, List.of())) {
            fresh.store().append(List.of(event("alice")));
            assertThat(fresh.jdbc().queryForList("SELECT row_hash FROM user_activity_events", String.class))
                    .singleElement().satisfies(hash -> assertThat(hash).startsWith("S:").hasSize(66));
            assertThat(fresh.chain().verify().intact()).isTrue();
            assertThat(fresh.chain().verify().algorithm()).isEqualTo("sha256");

            JournalStores.Fresh keyed = fresh.withKeys("key-1", List.of());
            keyed.store().append(List.of(event("bob")));

            UserActivityIntegrityReport report = keyed.chain().verify();
            assertThat(report.intact()).as(report.toString()).isTrue();
            assertThat(report.verifiedRows()).isEqualTo(2);
            assertThat(fresh.jdbc().queryForList("SELECT row_hash FROM user_activity_events ORDER BY seq", String.class))
                    .extracting(hash -> hash.charAt(0)).containsExactly('S', 'H');
        }
    }

    /**
     * Строка неизвестной версии схемы (её написал экземпляр новее этого) хешируется по новейшей
     * известной раскладке и сверки не ломает; её изменение по-прежнему замечается.
     */
    @Test
    void rowOfANewerSchemaVersionIsChainedAndStaysVerifiable() throws Exception {
        try (JournalStores.Fresh fresh = JournalStores.freshH2("key-1", List.of())) {
            UserActivityEvent newer = new UserActivityEvent(7, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:30Z"),
                    "carol", "carol", "LOGIN", "auth.login", "auth_session", "s-2", null, null, "SUCCESS", null,
                    null, null, null, null, null, null, null, false, 1, null, null, null, null, null);
            fresh.store().append(List.of(event("alice"), newer));

            UserActivityIntegrityReport report = fresh.chain().verify();
            assertThat(report.intact()).as(report.toString()).isTrue();
            assertThat(report.verifiedRows()).isEqualTo(2);

            fresh.jdbc().update("UPDATE user_activity_events SET user_id = 'mallory' WHERE schema_version = 7");
            assertThat(fresh.chain().verify().problems())
                    .extracting(UserActivityIntegrityReport.Problem::kind).containsExactly("modified");
        }
    }

    private static UserActivityEvent event(String userId) {
        return new UserActivityEvent(null, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:30.123456789Z"), userId,
                userId, "LOGIN", "auth.login", "auth_session", "s-1", null, null, "SUCCESS", null, "203.0.113.42",
                null, "POST", "/api/auth/login", "req-1", 200, null, false, 1, Map.of("session", "s-1"), null, null,
                null, null);
    }
}
