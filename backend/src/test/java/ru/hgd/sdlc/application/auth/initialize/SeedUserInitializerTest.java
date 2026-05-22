package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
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
