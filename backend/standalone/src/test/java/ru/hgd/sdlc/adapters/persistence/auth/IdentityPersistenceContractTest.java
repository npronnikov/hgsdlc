package ru.hgd.sdlc.adapters.persistence.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;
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
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Transactional
class IdentityPersistenceContractTest {
    @Autowired UserRepository users;
    @Autowired TeamRepository teams;
    @Autowired AuthSessionRepository sessions;

    @Test
    void actorRoleAndSessionMappingsPreservePersistedIdentityAndDetachedWrites() {
        var user = users.save(User.builder().id(UUID.randomUUID()).username("id-" + UUID.randomUUID())
                .displayName("Identity mapping").globalRole(GlobalRole.ADMIN).role(Role.ADMIN).roles(Set.of(Role.ADMIN))
                .passwordHash("hash").enabled(true).createdAt(Instant.now()).build());
        var session = sessions.save(AuthSession.builder().id(UUID.randomUUID()).user(user)
                .token(UUID.randomUUID().toString()).createdAt(Instant.now()).expiresAt(Instant.now().plusSeconds(120)).build());
        assertThat(sessions.findByTokenWithUser(session.getToken()).orElseThrow().getUser().getId()).isEqualTo(user.getId());

        user.setGlobalRole(GlobalRole.FLOW_CONFIGURATOR);
        user.setRole(Role.FLOW_CONFIGURATOR);
        user.setRoles(Set.of(Role.FLOW_CONFIGURATOR));
        assertThat(users.findById(user.getId()).orElseThrow().hasGlobalRole(GlobalRole.ADMIN)).isTrue();
        users.save(user);

        var reloaded = sessions.findByTokenWithUser(session.getToken()).orElseThrow().getUser();
        assertThat(reloaded.hasGlobalRole(GlobalRole.FLOW_CONFIGURATOR)).isTrue();
        assertThat(reloaded.getRoles()).containsExactly(Role.FLOW_CONFIGURATOR);
        assertThat(reloaded.getPasswordHash()).isEqualTo("hash");
        sessions.deleteByUserId(user.getId());
        assertThat(sessions.findByToken(session.getToken())).isEmpty();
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
