package ru.hgd.sdlc.adapters.persistence.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.auth.port.in.AuthSessionCleanup;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Transactional
class IdentityPersistenceContractTest {
    @Autowired UserRepository users;
    @Autowired TeamRepository teams;
    @Autowired AuthSessionRepository sessions;
    @Autowired AuthSessionCleanup cleanup;
    @Autowired AuthQueryUseCase auth;
    @Autowired JdbcTemplate jdbc;

    @Test
    void actorRoleAndSessionMappingsPreservePersistedIdentityAndDetachedWrites() {
        var user = users.save(User.builder().id(UUID.randomUUID()).username("id-" + UUID.randomUUID())
                .displayName("Identity mapping").globalRole(GlobalRole.ADMIN).role(Role.ADMIN).roles(Set.of(Role.ADMIN))
                .passwordHash("hash").enabled(true).createdAt(Instant.now()).build());
        String token = UUID.randomUUID().toString();
        var session = sessions.save(AuthSession.builder().id(UUID.randomUUID()).user(user)
                .createdAt(Instant.now()).expiresAt(Instant.now().plusSeconds(120)).build(), token);
        assertThat(sessions.findByTokenWithUser(token).orElseThrow().getUser().getId()).isEqualTo(user.getId());
        String digest = jdbc.queryForObject("SELECT token_hash FROM sessions WHERE id = ?", String.class, session.getId());
        assertThat(digest).isEqualTo(SessionTokenHasher.hash(token));
        assertThat(sessions.findByToken(digest)).isEmpty();
        assertThat(auth.authenticate(digest)).isNull();
        assertThat(auth.authenticate(token).getId()).isEqualTo(user.getId());
        assertThat(sessions.findByToken(null)).isEmpty();
        assertThat(sessions.findByToken(" ")).isEmpty();

        user.setGlobalRole(GlobalRole.FLOW_CONFIGURATOR);
        user.setRole(Role.FLOW_CONFIGURATOR);
        user.setRoles(Set.of(Role.FLOW_CONFIGURATOR));
        assertThat(users.findById(user.getId()).orElseThrow().hasGlobalRole(GlobalRole.ADMIN)).isTrue();
        users.save(user);

        var reloaded = sessions.findByTokenWithUser(token).orElseThrow().getUser();
        assertThat(reloaded.hasGlobalRole(GlobalRole.FLOW_CONFIGURATOR)).isTrue();
        assertThat(reloaded.getRoles()).containsExactly(Role.FLOW_CONFIGURATOR);
        assertThat(reloaded.getPasswordHash()).isEqualTo("hash");
        sessions.deleteByUserId(user.getId());
        assertThat(sessions.findByToken(token)).isEmpty();
    }

    @Test
    void cleanupDeletesOnlyReportedExpiredSessionsInBatchesAndKeepsBoundaryAndFutureSessions() {
        Instant cutoff = Instant.parse("2000-01-01T00:00:00Z");
        var user = users.save(User.builder().id(UUID.randomUUID()).username("cleanup-" + UUID.randomUUID())
                .displayName("Cleanup mapping").passwordHash("hash").enabled(true).createdAt(cutoff).build());
        String oldest = saveSession(user, cutoff.minusSeconds(2));
        String expired = saveSession(user, cutoff.minusSeconds(1));
        String boundary = saveSession(user, cutoff);
        String future = saveSession(user, cutoff.plusSeconds(1));

        // истечение, ещё не записанное в журнал действий, не удаляется: строка ждёт плановой проверки
        assertThat(cleanup.deleteExpired(cutoff, 1)).isZero();
        assertThat(sessions.findByToken(oldest)).isPresent();
        assertThat(cleanup.deleteExpired(cutoff, 1)).isZero();

        // проверка берёт истёкшие сессии партией и отмечает каждую; будущее истечение она не трогает
        List<AuthSession> reported = sessions.findExpiredUnreported(cutoff, 10);
        assertThat(reported).extracting(AuthSession::getId)
                .containsExactlyInAnyOrderElementsOf(Stream.of(oldest, expired, boundary)
                        .map(token -> sessions.findByToken(token).orElseThrow().getId()).toList());
        for (AuthSession session : reported) {
            assertThat(sessions.markExpiredReported(session.getId(), cutoff)).isTrue();
        }
        assertThat(sessions.markExpiredReported(reported.get(0).getId(), cutoff)).isFalse();
        assertThat(sessions.findExpiredUnreported(cutoff, 10)).isEmpty();

        assertThat(cleanup.deleteExpired(cutoff, 1)).isEqualTo(1);
        assertThat(sessions.findByToken(oldest)).isEmpty();
        assertThat(sessions.findByToken(expired)).isPresent();
        assertThat(cleanup.deleteExpired(cutoff, 1)).isEqualTo(1);
        assertThat(sessions.findByToken(expired)).isEmpty();
        assertThat(cleanup.deleteExpired(cutoff, 1)).isZero();
        assertThat(sessions.findByToken(boundary)).isPresent();
        assertThat(sessions.findByToken(future)).isPresent();
    }

    private String saveSession(User user, Instant expiresAt) {
        String token = UUID.randomUUID().toString();
        sessions.save(AuthSession.builder().id(UUID.randomUUID()).user(user)
                .createdAt(expiresAt.minusSeconds(86400)).expiresAt(expiresAt).build(), token);
        return token;
    }

    @Test
    void teamRevisionReturnedByPersistenceIsTheNextOptimisticRevision() {
        var now = Instant.now();
        var original = teams.save(Team.builder().id(UUID.randomUUID()).name("Team mapping")
                .status(TeamStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        long previous = original.getResourceVersion();
        original.setName("Updated team mapping");
        original.setUpdatedAt(now.plusSeconds(1));
        assertThat(teams.findById(original.getId()).orElseThrow().getName()).isEqualTo("Team mapping");
        var updated = teams.save(original);
        assertThat(updated.getResourceVersion()).isGreaterThan(previous);
        assertThat(teams.findById(updated.getId()).orElseThrow().getResourceVersion()).isEqualTo(updated.getResourceVersion());
    }
}
