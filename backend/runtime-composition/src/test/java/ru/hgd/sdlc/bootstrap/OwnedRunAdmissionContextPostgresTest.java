package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository.LaunchInput;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = OwnedRunAdmissionContextPostgresTest.TestApplication.class, properties = {
                "runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "hgsdlc.application.role=api",
        "hgsdlc.worker.execution-profile-key=core-admission",
        "spring.config.import=classpath:scm-defaults.properties",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class OwnedRunAdmissionContextPostgresTest {
    private static final String PROFILE = "core-admission";
    private static final long REVISION = 17;

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    Path workspace;

    @Autowired private OwnedRunAdmission admission;
    @Autowired private RunUserFilePreparation filePreparation;
    @Autowired private SettingsRepository settings;
    @Autowired private WorkerRegistryRepository registry;
    @Autowired private RunWorkerQueueRepository queue;
    @Autowired private OwnedRunCreationRepository creation;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeEach
    void seedSettingsAndClearOwners() {
        jdbc.update("DELETE FROM run_input_files");
        jdbc.update("DELETE FROM runs");
        jdbc.update("DELETE FROM run_workers");
        saveSetting(WorkerExecutionSettings.REVISION_KEY, Long.toString(REVISION));
        saveSetting("runtime.worker.heartbeat-stale-after", "37s");
    }

    @Test
    void placesRunsOnCompatibleReadyWorkersAndPersistsOrderedOriginalBytes() {
        registerReady("a-incompatible", "different-profile", REVISION);
        registerReady("a-old-settings", PROFILE, REVISION - 1);
        registerReady("a-stale-heartbeat", PROFILE, REVISION);
        jdbc.update("UPDATE run_workers SET last_heartbeat_at = clock_timestamp() - interval '1 minute' WHERE worker_id = ?",
                "a-stale-heartbeat");
        registerReady("b-eligible", PROFILE, REVISION);
        registerReady("c-eligible", PROFILE, REVISION);
        var requirements = admission.preflight();
        assertThat(requirements).isEqualTo(new OwnedRunAdmission.Requirements(PROFILE, REVISION, Duration.ofSeconds(37)));

        var firstRun = newRun();
        var firstInsert = admission.prepareInsert(requirements, List.of());
        transaction.executeWithoutResult(status -> firstInsert.get().accept(firstRun));
        assertThat(queue.findOwner(firstRun.getId())).contains("b-eligible");

        var run = newRun();
        byte[] firstBytes = "first\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] secondBytes = "вложение\n".getBytes(StandardCharsets.UTF_8);
        var files = filePreparation.prepareRunInputs(List.of(new LaunchInput(0, "z.txt", firstBytes),
                new LaunchInput(1, "a.txt", secondBytes)));
        var insert = admission.prepareInsert(requirements, files);
        transaction.executeWithoutResult(status -> insert.get().accept(run));

        assertThat(queue.findOwner(run.getId())).contains("c-eligible");
        Path expectedRoot = workspace.resolve("c-eligible/runs").resolve(run.getId().toString());
        assertThat(jdbc.queryForObject("SELECT workspace_root FROM runs WHERE id = ?", String.class, run.getId()))
                .isEqualTo(expectedRoot.toString());
        assertThat(expectedRoot.getParent()).doesNotExist();
        var inputs = creation.findLaunchInputs(run.getId());
        assertThat(inputs).extracting(LaunchInput::ordinal).containsExactly(0, 1);
        assertThat(inputs).extracting(LaunchInput::name).containsExactly("z.txt", "a.txt");
        assertThat(inputs.get(0).content()).containsExactly(firstBytes);
        assertThat(inputs.get(1).content()).containsExactly(secondBytes);
    }

    @Test
    void callerRollbackRemovesBothRunAndAttachmentBytes() {
        registerReady("eligible", PROFILE, REVISION);
        var run = newRun();
        var files = filePreparation.prepareRunInputs(List.of(new LaunchInput(0, "input.txt", new byte[]{'a'})));
        var insert = admission.prepareInsert(admission.preflight(), files);
        transaction.executeWithoutResult(status -> {
            insert.get().accept(run);
            assertThat(queue.findOwner(run.getId())).contains("eligible");
            assertThat(creation.findLaunchInputs(run.getId())).hasSize(1);
            status.setRollbackOnly();
        });
        assertThat(queue.findOwner(run.getId())).isEmpty();
        assertThat(creation.findLaunchInputs(run.getId())).isEmpty();
    }

    @Test
    void noCompatibleWorkerLeavesNoRun() {
        registerReady("incompatible", PROFILE, REVISION - 1);
        var run = newRun();
        var insert = admission.prepareInsert(admission.preflight(), List.of());
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> insert.get().accept(run)))
                .isInstanceOf(RunWorkerUnavailableException.class)
                .hasMessage("No compatible ready worker");
        assertThat(queue.findOwner(run.getId())).isEmpty();
    }

    @Test
    void rejectsRunWhenSettingsChangeAfterPreflight() {
        registerReady("eligible", PROFILE, REVISION);
        var run = newRun();
        var insert = admission.prepareInsert(admission.preflight(), List.of());
        saveSetting(WorkerExecutionSettings.REVISION_KEY, Long.toString(REVISION + 1));
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> insert.get().accept(run)))
                .isInstanceOf(RunWorkerUnavailableException.class)
                .hasMessage("Worker settings changed during launch preparation");
        assertThat(queue.findOwner(run.getId())).isEmpty();
    }

    @Test
    void benchmarkLaunchRejectsReplacedSourceGeneration() {
        var owner = registerReady("benchmark-source", PROFILE, REVISION);
        var insert = admission.prepareBenchmarkInsert(admission.preflight(), owner.identity());
        var replacement = new Identity(owner.identity().workerId(), UUID.randomUUID());
        assertThat(registry.replaceStarting(new Registration(replacement, owner.endpoint(), owner.workspaceRoot(),
                PROFILE, 1, owner.workspaceBindingId()), owner.identity().incarnationId())).isTrue();
        assertThat(registry.recordSettingsApplied(replacement, REVISION, 1)).isTrue();
        assertThat(registry.markReady(replacement, REVISION)).isTrue();

        var run = newRun();
        run.setLaunchSource(RunLaunchSource.BENCHMARK);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> insert.get().accept(run)))
                .isInstanceOf(RunWorkerUnavailableException.class)
                .hasMessage("The benchmark source worker is unavailable");
        assertThat(queue.findOwner(run.getId())).isEmpty();

        var currentInsert = admission.prepareBenchmarkInsert(admission.preflight(), replacement);
        transaction.executeWithoutResult(status -> currentInsert.get().accept(run));
        assertThat(queue.findOwner(run.getId())).contains(replacement.workerId());
    }

    private Registration registerReady(String workerId, String profile, long revision) {
        var identity = new Identity(workerId, UUID.randomUUID());
        var root = workspace.resolve("unused").resolve("..").resolve(workerId);
        var registration = new Registration(identity, URI.create("http://" + workerId + ":8080"),
                root.toString(), profile, 1, UUID.randomUUID());
        assertThat(registry.insertStarting(registration)).isTrue();
        assertThat(registry.recordSettingsApplied(identity, revision, 1)).isTrue();
        assertThat(registry.markReady(identity, revision)).isTrue();
        return registration;
    }

    private void saveSetting(String key, String value) {
        settings.save(SystemSetting.builder().settingKey(key).settingValue(value).updatedAt(Instant.now()).build());
    }

    private RunEntity newRun() {
        return RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID()).targetBranch("main")
                .flowCanonicalName("fixture@1").flowSnapshotJson("{}").status(RunStatus.CREATED)
                .currentNodeId("start").featureRequest("fixture").createdBy("test").createdAt(Instant.now()).build();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({RuntimeCompositionConfiguration.class, OwnedRunAdmissionConfiguration.class})
    static class TestApplication {
    }
}
