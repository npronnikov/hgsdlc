package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.team.Team;
import org.mockito.Mockito;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.security.crypto.password.PasswordEncoder;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class SeedUserInitializerTest {

    @Test
    void runPreservesPasswordForExistingSeedUser() {
        User existingAdmin = User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .role(Role.ADMIN)
                .roles(Set.of(Role.ADMIN))
                .passwordHash("changed-password-hash")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
        UserRepository userRepository = Mockito.mock(UserRepository.class);
        Mockito.when(userRepository.findByUsername("admin")).thenReturn(Optional.of(existingAdmin));
        PasswordEncoder passwordEncoder = Mockito.mock(PasswordEncoder.class);
        Mockito.when(passwordEncoder.encode("admin")).thenReturn("seed-password-hash");

        SeedUserInitializer initializer = new SeedUserInitializer(
                userRepository,
                passwordEncoder,
                propertiesWithAdminSeed(),
                Mockito.mock(TeamRepository.class)
        );

        initializer.run(new DefaultApplicationArguments());

        Assertions.assertEquals("changed-password-hash", existingAdmin.getPasswordHash());
        Mockito.verify(passwordEncoder, Mockito.never()).encode(Mockito.anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEV", "QA", "SA"})
    void seedKeepsExactTeamRoleForExplicitAndLegacyConfiguration(String role) {
        for (boolean legacy : List.of(false, true)) {
            AuthProperties.SeedUser seed = new AuthProperties.SeedUser();
            seed.setUsername("team-seed");
            seed.setPassword("password123");
            if (legacy) seed.setRoles(List.of(role));
            else seed.setTeamRole(role);
            AuthProperties properties = new AuthProperties();
            properties.setSeedUsers(List.of(seed));
            UserRepository users = Mockito.mock(UserRepository.class);
            TeamRepository teams = Mockito.mock(TeamRepository.class);
            UUID teamId = UUID.randomUUID();
            Mockito.when(teams.findDefaultTeam()).thenReturn(Optional.of(Team.builder().id(teamId).build()));
            new SeedUserInitializer(users, Mockito.mock(PasswordEncoder.class), properties, teams)
                    .run(new DefaultApplicationArguments());
            ArgumentCaptor<List<User>> captured = ArgumentCaptor.forClass(List.class);
            Mockito.verify(users).saveAll(captured.capture());
            User user = captured.getValue().get(0);
            Assertions.assertEquals(TeamRole.valueOf(role), user.getTeamRole());
            Assertions.assertEquals(teamId, user.getTeamId());
            Assertions.assertEquals(Set.of(Role.valueOf(role)), user.getEffectiveRoles());
            Assertions.assertEquals(Role.valueOf(role), user.getRole());
        }
    }

    private AuthProperties propertiesWithAdminSeed() {
        AuthProperties.SeedUser admin = new AuthProperties.SeedUser();
        admin.setUsername("admin");
        admin.setDisplayName("Admin");
        admin.setPassword("admin");
        admin.setGlobalRole("ADMIN");
        AuthProperties properties = new AuthProperties();
        properties.setSeedUsers(List.of(admin));
        return properties;
    }
}
