package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * V07/V12: name 255 и валидность allowed_project_ids проверяются до генерации
 * секрета и записи; null внутри множества — 400 вместо NPE.
 */
class ApiKeyServiceStorageTest {

    private final ApiKeyRepository repository = mock(ApiKeyRepository.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
    private final ApiKeyService service = new ApiKeyService(repository, passwordEncoder);

    private static Set<String> setOf(String... values) {
        return new HashSet<>(Arrays.asList(values));
    }

    @Test
    void nameAtLimitIsAccepted() {
        service.createApiKey("k".repeat(255), Instant.now().plusSeconds(60),
                setOf("0d6f1f0a-0000-0000-0000-000000000001"), "tester");
        verify(repository).save(any());
    }

    @Test
    void nameOverLimitRejectedBeforeSecretGeneration() {
        assertThatThrownBy(() -> service.createApiKey("k".repeat(256), Instant.now().plusSeconds(60),
                setOf("0d6f1f0a-0000-0000-0000-000000000001"), "tester"))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo("max_length");
                    assertThat(violation.path()).isEqualTo("/name");
                });
        // ключ не сгенерирован и не сохранён
        verify(passwordEncoder, never()).encode(any());
        verify(repository, never()).save(any());
    }

    @Test
    void nullProjectIdRejectedAsViolationNotNpe() {
        assertThatThrownBy(() -> service.createApiKey("ok", Instant.now().plusSeconds(60),
                setOf((String) null), "tester"))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo("required");
                    assertThat(violation.path()).isEqualTo("/allowed_project_ids");
                });
        verify(repository, never()).save(any());
    }

    @Test
    void invalidUuidProjectIdRejectedWithFormatViolation() {
        assertThatThrownBy(() -> service.createApiKey("ok", Instant.now().plusSeconds(60),
                setOf("0d6f1f0a-0000-0000-0000-000000000001", "not-a-uuid"), "tester"))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    List<ValidationViolation> violations = ex.getViolations();
                    assertThat(violations).hasSize(1);
                    assertThat(violations.get(0).code()).isEqualTo("invalid_format");
                    assertThat(violations.get(0).path()).isEqualTo("/allowed_project_ids");
                });
        verify(repository, never()).save(any());
    }

    @Test
    void updateProjectsNullRejectedBeforeLookup() {
        assertThatThrownBy(() -> service.updateApiKeyProjects(java.util.UUID.randomUUID(),
                setOf((String) null)))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).code()).isEqualTo("required"));
        verify(repository, never()).findById(any());
    }
}
