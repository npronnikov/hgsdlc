package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.application.shared.secret.SecretNotFoundException;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class ExternalAdapterConfigServiceSecretLifecycleTest extends RuntimeIntegrationTestBase {
    @Autowired
    private ExternalAdapterConfigService service;
    @Autowired
    private SecretStorePort secrets;
    @Autowired
    private TransactionTemplate transactions;

    private UUID projectId;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        projectId = createProject("https://example.com/secret-lifecycle.git").getId();
    }

    private ExternalAdapterConfigService.CreateCommand command(String name, String secret) {
        return new ExternalAdapterConfigService.CreateCommand(projectId, "jenkins", name, """
                connection:
                  baseUrl: http://127.0.0.1:8089
                  username: demo
                job:
                  path: e2e/gate-job
                """, secret, false, ExternalGateCompletionMode.POLLING, null);
    }

    private ExternalAdapterConfigService.UpdateCommand update(String name, String secret) {
        return new ExternalAdapterConfigService.UpdateCommand(name, null, secret, null, null, null);
    }

    private int countSecrets() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM secret_store_entries", Integer.class);
    }

    private void assertSecret(String reference, String expected) {
        assertThat(secrets.resolve(reference)).isEqualTo(expected.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void bothCreateEntryPointsRollBackWithOuterTransaction() {
        int initial = countSecrets();
        transactions.executeWithoutResult(status -> {
            service.create(command("first", "secret-one"));
            service.createWithToken(command("second", "secret-two"));
            status.setRollbackOnly();
        });
        assertThat(service.listByProject(projectId)).isEmpty();
        assertThat(countSecrets()).isEqualTo(initial);
    }

    @Test
    void createConflictDoesNotOrphanSecret() {
        var existing = service.create(command("first", "secret-one"));
        int initial = countSecrets();
        assertThatThrownBy(() -> service.createWithToken(command("first", "secret-two")))
                .isInstanceOf(ValidationException.class);
        assertThat(countSecrets()).isEqualTo(initial);
        assertSecret(existing.getSecretRef(), "secret-one");
    }

    @Test
    void updateConflictAndOuterRollbackKeepOldSecret() {
        var existing = service.create(command("first", "secret-one"));
        service.create(command("second", "unrelated"));
        int initial = countSecrets();
        assertThatThrownBy(() -> service.update(existing.getId(), update("second", "secret-two")))
                .isInstanceOf(ValidationException.class);
        transactions.executeWithoutResult(status -> {
            service.update(existing.getId(), update("renamed", "secret-three"));
            status.setRollbackOnly();
        });
        var row = service.get(existing.getId());
        assertThat(row.getDisplayName()).isEqualTo("first");
        assertThat(row.getSecretRef()).isEqualTo(existing.getSecretRef());
        assertSecret(row.getSecretRef(), "secret-one");
        assertThat(countSecrets()).isEqualTo(initial);
    }

    @Test
    void rotationAndDeleteCommitTogetherWithConfiguration() {
        var existing = service.create(command("first", "secret-one"));
        int initial = countSecrets();
        var updated = service.updateWithToken(existing.getId(), update("renamed", "secret-two")).adapter();
        assertThat(updated.getId()).isEqualTo(existing.getId());
        assertThat(updated.getDisplayName()).isEqualTo("renamed");
        assertSecret(updated.getSecretRef(), "secret-two");
        assertThatThrownBy(() -> secrets.resolve(existing.getSecretRef())).isInstanceOf(SecretNotFoundException.class);
        assertThat(countSecrets()).isEqualTo(initial);
        transactions.executeWithoutResult(status -> {
            service.delete(projectId, existing.getId());
            status.setRollbackOnly();
        });
        assertSecret(service.get(existing.getId()).getSecretRef(), "secret-two");
        service.delete(projectId, existing.getId());
        assertThatThrownBy(() -> secrets.resolve(updated.getSecretRef())).isInstanceOf(SecretNotFoundException.class);
        assertThat(countSecrets()).isEqualTo(initial - 1);
    }

    @Test
    void failedSecretDeletionRollsBackReplacementAndDeletion() {
        var existing = service.create(command("first", "secret-one"));
        int initial = countSecrets();
        jdbcTemplate.execute("CREATE TABLE fixture_secret_guard (id UUID REFERENCES secret_store_entries(id))");
        try {
            jdbcTemplate.update("INSERT INTO fixture_secret_guard (id) VALUES (?)",
                    UUID.fromString(existing.getSecretRef().substring("encdb://".length())));
            assertThatThrownBy(() -> service.update(existing.getId(), update("renamed", "secret-two")))
                    .isInstanceOf(RuntimeException.class);
            assertThatThrownBy(() -> service.delete(projectId, existing.getId())).isInstanceOf(RuntimeException.class);
            assertThat(service.get(existing.getId()).getDisplayName()).isEqualTo("first");
            assertSecret(service.get(existing.getId()).getSecretRef(), "secret-one");
            assertThat(countSecrets()).isEqualTo(initial);
        } finally {
            jdbcTemplate.execute("DROP TABLE fixture_secret_guard");
        }
        service.delete(projectId, existing.getId());
        assertThat(countSecrets()).isEqualTo(initial - 1);
    }

    @Test
    void invalidUpdateDoesNotStoreNewOutboundSecret() {
        var existing = service.create(command("first", "secret-one"));
        int initial = countSecrets();
        assertThatThrownBy(() -> service.update(existing.getId(), new ExternalAdapterConfigService.UpdateCommand(
                null, null, "secret-two", null, ExternalGateCompletionMode.POLLING, 1)))
                .isInstanceOf(ValidationException.class);
        assertThat(countSecrets()).isEqualTo(initial);
        assertSecret(existing.getSecretRef(), "secret-one");
    }
}
