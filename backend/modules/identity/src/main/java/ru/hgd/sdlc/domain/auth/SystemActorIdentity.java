package ru.hgd.sdlc.domain.auth;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Reserved synthetic identities that can never be provisioned as interactive user accounts. */
public final class SystemActorIdentity {
    public static final String BENCHMARK_USERNAME = "benchmark-system";
    public static final UUID BENCHMARK_USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private SystemActorIdentity() {}

    public static boolean reservedUsername(String username) {
        return BENCHMARK_USERNAME.equalsIgnoreCase(username);
    }

    public static boolean isBenchmarkIdentity(UUID id, String username) {
        return BENCHMARK_USER_ID.equals(id) && BENCHMARK_USERNAME.equals(username);
    }

    public static User benchmarkUser() {
        return User.builder()
                .id(BENCHMARK_USER_ID)
                .username(BENCHMARK_USERNAME)
                .displayName("Benchmark System")
                .globalRole(GlobalRole.ADMIN)
                .role(Role.ADMIN)
                .roles(Set.of(Role.ADMIN))
                .passwordHash("")
                .enabled(true)
                .createdAt(Instant.EPOCH)
                .build();
    }
}
