package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;
import ru.hgd.sdlc.domain.auth.AuthBootstrapStatus;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class InitialAdminBootstrapServiceTest {
    @Mock
    private AuthBootstrapStateRepository stateRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private UserAccountPolicy userAccountPolicy;
    @Mock
    private PasswordEncoder passwordEncoder;

    private AuthBootstrapState state;
    private InitialAdminBootstrapService service;

    @BeforeEach
    void setUp() {
        state = AuthBootstrapState.builder()
                .id(AuthBootstrapState.SINGLETON_ID)
                .status(AuthBootstrapStatus.PENDING)
                .build();
        service = new InitialAdminBootstrapService(
                stateRepository,
                userRepository,
                userAccountPolicy,
                passwordEncoder
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void completedStateDoesNotReadSecretOrTouchUsers() {
        state.setStatus(AuthBootstrapStatus.CREATED);
        when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
        Supplier<String> secret = mock(Supplier.class);

        service.bootstrap(null, secret);

        verifyNoInteractions(secret, userRepository, passwordEncoder, userAccountPolicy);
    }

    @Test
    @SuppressWarnings("unchecked")
    void existingInstallationIsAdoptedWithoutReadingSecret() {
        when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
        when(userRepository.existsAny()).thenReturn(true);
        Supplier<String> secret = mock(Supplier.class);

        service.bootstrap(null, secret);

        assertEquals(AuthBootstrapStatus.ADOPTED_EXISTING, state.getStatus());
        verifyNoInteractions(secret, passwordEncoder, userAccountPolicy);
        verify(stateRepository).save(state);
    }

    @Test
    void emptyInstallationCreatesOneGlobalAdmin() {
        when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
        when(userRepository.existsAny()).thenReturn(false);
        when(userAccountPolicy.normalizeUsername(" Owner ")).thenReturn("owner");
        when(passwordEncoder.encode("customer-secret")).thenReturn("hash");
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.bootstrap(" Owner ", () -> "customer-secret");

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        User admin = captor.getValue();
        assertEquals("owner", admin.getUsername());
        assertEquals("owner", admin.getDisplayName());
        assertEquals(GlobalRole.ADMIN, admin.getGlobalRole());
        assertEquals(Role.ADMIN, admin.getRole());
        assertEquals(Set.of(Role.ADMIN), admin.getRoles());
        assertEquals("hash", admin.getPasswordHash());
        assertEquals(AuthBootstrapStatus.CREATED, state.getStatus());
        assertEquals(admin.getId(), state.getAdminUserId());
        verify(userAccountPolicy).validatePassword("customer-secret");
    }

    @Test
    void failedSecretReadLeavesPendingStateUnsaved() {
        when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
        when(userRepository.existsAny()).thenReturn(false);
        when(userAccountPolicy.normalizeUsername("owner")).thenReturn("owner");

        assertThrows(IllegalStateException.class,
                () -> service.bootstrap("owner", () -> {
                    throw new IllegalStateException("secret unavailable");
                }));

        assertEquals(AuthBootstrapStatus.PENDING, state.getStatus());
        verify(stateRepository, never()).save(any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void successfulBootstrapNeverLogsPassword(CapturedOutput output) {
        when(stateRepository.lockSingleton()).thenReturn(Optional.of(state));
        when(userRepository.existsAny()).thenReturn(false);
        when(userAccountPolicy.normalizeUsername("owner")).thenReturn("owner");
        when(passwordEncoder.encode("customer-secret")).thenReturn("hash");
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.bootstrap("owner", () -> "customer-secret");

        assertThat(output).doesNotContain("customer-secret");
    }
}
