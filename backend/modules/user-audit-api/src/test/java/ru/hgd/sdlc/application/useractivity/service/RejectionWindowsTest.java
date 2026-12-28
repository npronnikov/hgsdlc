package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class RejectionWindowsTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-22T10:00:00Z"));
    private final List<UserActivityRecord> written = new ArrayList<>();
    private final RejectionWindows windows = new RejectionWindows(60, now::get);

    /** Повторы закрывшегося окна дописываются один раз, даже если в это же окно пришёл новый запрос. */
    @Test
    void repeatsOfAClosedWindowAreWrittenOnce() {
        offer("ip|user_not_found|a", "ip");
        offer("ip|user_not_found|a", "ip");
        offer("ip|user_not_found|a", "ip");

        now.set(now.get().plus(Duration.ofSeconds(61)));
        windows.flush(written::add);
        // окно закрылось, но его повторы уже дописаны: новый запрос того же ключа пишет только себя
        offer("ip|user_not_found|a", "ip");

        assertThat(written).hasSize(3);
        assertThat(written.get(1).getCoalesceCount()).isEqualTo(2);
        assertThat(written.get(1).getDetails()).containsEntry("repeats", true);
        assertThat(written.get(2).getCoalesceCount()).isEqualTo(1);
        assertThat(windows.overflowed()).isZero();
    }

    /** Поток неизвестных логинов с одного адреса не занимает весь бюджет: у других клиентов остаются свои окна. */
    @Test
    void oneAddressCannotTakeTheWholeBudget() {
        for (int i = 0; i < RejectionWindows.MAX_KEYS_PER_ADDRESS + 500; i++) {
            offer("attacker|user_not_found|user-" + i, "attacker");
        }

        offer("client|user_not_found|alice", "client");

        assertThat(written.stream().filter(event -> "client".equals(event.getContext().ip())).toList()).hasSize(1);
        assertThat(written.stream().filter(event -> "attacker".equals(event.getContext().ip())).toList())
                .hasSize(RejectionWindows.MAX_KEYS_PER_ADDRESS);
        assertThat(windows.overflowed()).isEqualTo(500);
    }

    /** Карта полна — закрывшиеся окна уступают место новым ключам, их повторы дописываются. */
    @Test
    void closedWindowsAreEvictedWhenANewKeyNeedsRoom() {
        for (int i = 0; i < RejectionWindows.MAX_KEYS / RejectionWindows.MAX_KEYS_PER_ADDRESS; i++) {
            String address = "10.0." + i + ".1";
            for (int j = 0; j < RejectionWindows.MAX_KEYS_PER_ADDRESS; j++) {
                offer(address + "|user_not_found|user-" + j, address);
            }
            offer(address + "|user_not_found|user-0", address);
        }
        assertThat(written).hasSize(RejectionWindows.MAX_KEYS);
        // новое окно не помещается: событие потеряно сосчитанным
        assertThat(windows.openWindows()).isEqualTo(RejectionWindows.MAX_KEYS);
        offer("10.9.9.9|user_not_found|alice", "10.9.9.9");
        assertThat(windows.openWindows()).isEqualTo(RejectionWindows.MAX_KEYS);
        assertThat(windows.overflowed()).isEqualTo(1);

        now.set(now.get().plus(Duration.ofSeconds(61)));
        offer("10.9.9.9|user_not_found|alice", "10.9.9.9");

        // повторы закрытых окон дописаны, освободив место; событие нового ключа записано
        assertThat(written).hasSize(RejectionWindows.MAX_KEYS + 10 + 1);
        assertThat(written.stream().filter(event -> event.getDetails() != null
                && Boolean.TRUE.equals(event.getDetails().get("repeats"))).toList()).hasSize(10);
        assertThat(written.getLast().getContext().ip()).isEqualTo("10.9.9.9");
        assertThat(windows.overflowed()).isEqualTo(1);
    }

    private void offer(String key, String address) {
        windows.offer(key, address, UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED).action("auth.login").userId(UserActivityRecord.ANONYMOUS)
                .result(ActivityResult.DENIED).errorCode("user_not_found")
                .context(new ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext(
                        address, "JUnit/1", "POST", "/api/auth/login", "req", 401))
                .build(), written::add);
    }
}
