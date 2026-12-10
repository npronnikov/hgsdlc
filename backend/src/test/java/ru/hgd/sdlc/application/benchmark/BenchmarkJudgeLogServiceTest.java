package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BenchmarkJudgeLogServiceTest {
    @TempDir Path temp;

    @Test
    void usesCaseOwnerAndChecksIncarnationAfterSourcePurge() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:judge_owner_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, project_id UUID NOT NULL)");
        jdbc.execute("""
                CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID NOT NULL,
                    ordinal INT NOT NULL, worker_id VARCHAR NOT NULL, source_run_id UUID)
                """);
        jdbc.execute("CREATE TABLE benchmark_case_evidence(run_case_id UUID PRIMARY KEY, root_path VARCHAR NOT NULL)");
        jdbc.execute("""
                CREATE TABLE benchmark_evaluations(id UUID PRIMARY KEY, run_case_id UUID NOT NULL,
                    attempt_no INT NOT NULL, status VARCHAR NOT NULL)
                """);
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        UUID evaluationId = UUID.randomUUID();
        Path volume = temp.toRealPath();
        Path caseRoot = volume.resolve("benchmark-evidence").resolve(runId.toString()).resolve("case-3");
        Path judge = Files.createDirectories(caseRoot.resolve("judge"));
        Files.writeString(judge.resolve("attempt-1.stderr.log"), "still on the case volume");
        jdbc.update("INSERT INTO benchmark_runs VALUES(?,?)", runId, projectId);
        jdbc.update("INSERT INTO benchmark_run_cases VALUES(?,?,3,'owner',NULL)", caseId, runId);
        jdbc.update("INSERT INTO benchmark_case_evidence VALUES(?,?)", caseId, caseRoot.toString());
        jdbc.update("INSERT INTO benchmark_evaluations VALUES(?,?,1,'VALID')", evaluationId, caseId);

        var owner = new Identity("owner", UUID.randomUUID());
        var workers = new StaticListableBeanFactory();
        var registry = mock(WorkerRegistryRepository.class);
        var session = mock(WorkerRegistrationSession.class);
        var auth = mock(AuthorizationService.class);
        var actor = mock(User.class);
        var remote = mock(BenchmarkJudgeLogReader.class);
        workers.addBean("localOwner", session);
        workers.addBean("remoteOwner", remote);
        when(session.identity()).thenReturn(owner);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var registration = new Registration(owner, URI.create("http://worker.invalid"), volume.toString(), "local", 1);
        when(registry.findByWorkerId("owner")).thenReturn(Optional.of(
                new Entry(registration, State.READY, Instant.now(), 0, false, false, null)));
        var service = new BenchmarkJudgeLogService(jdbc, workers.getBeanProvider(BenchmarkJudgeLogReader.class),
                workers.getBeanProvider(WorkerRegistrationSession.class), registry, auth);
        ReflectionTestUtils.setField(service, "ownerSchemaEnabled", true);

        service.read(runId, caseId, evaluationId, "stderr", 0, "Bearer provided");
        verify(remote).readLog("owner", runId, caseId, evaluationId, "stderr", 0, "Bearer provided");
        assertEquals("still on the case volume",
                service.readOwned(runId, caseId, evaluationId, "stderr", 0, owner, actor).content());
        verify(auth).requireProjectView(projectId, actor);
        assertThrows(RunWorkerUnavailableException.class, () -> service.readOwned(runId, caseId, evaluationId,
                "stderr", 0, new Identity("owner", UUID.randomUUID()), actor));
        jdbc.update("UPDATE benchmark_case_evidence SET root_path=?", volume.toString());
        assertThrows(ValidationException.class,
                () -> service.readOwned(runId, caseId, evaluationId, "stderr", 0, owner, actor));
    }

    @Test
    void readsOnlyTheRequestedEvaluationLogInBoundedChunks() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:judge_logs_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID NOT NULL)");
        jdbc.execute("CREATE TABLE benchmark_case_evidence(run_case_id UUID PRIMARY KEY, root_path VARCHAR(2048) NOT NULL)");
        jdbc.execute("CREATE TABLE benchmark_evaluations(id UUID PRIMARY KEY, run_case_id UUID NOT NULL, attempt_no INT NOT NULL, status VARCHAR(32) NOT NULL)");
        UUID runId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        UUID evaluationId = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_run_cases VALUES(?,?)", caseId, runId);
        jdbc.update("INSERT INTO benchmark_case_evidence VALUES(?,?)", caseId, temp.toString());
        jdbc.update("INSERT INTO benchmark_evaluations VALUES(?,?,?,?)", evaluationId, caseId, 2, "RUNNING");
        Path judge = Files.createDirectory(temp.resolve("judge"));
        Files.writeString(judge.resolve("attempt-2.stdout.log"), "first\nsecond\n");
        Files.writeString(judge.resolve("attempt-2.stderr.log"), "warning\n");
        BenchmarkJudgeLogService service = new BenchmarkJudgeLogService(jdbc);

        var first = service.read(runId, caseId, evaluationId, "stdout", 0);
        assertEquals("first\nsecond\n", first.content());
        assertEquals(13, first.offset());
        assertTrue(first.running());
        assertEquals("", service.read(runId, caseId, evaluationId, "stdout", first.offset()).content());
        assertEquals("warning\n", service.read(runId, caseId, evaluationId, "stderr", 0).content());
        assertThrows(NotFoundException.class, () -> service.read(UUID.randomUUID(), caseId, evaluationId, "stdout", 0));
        assertThrows(ValidationException.class, () -> service.read(runId, caseId, evaluationId, "prompt", 0));
        assertThrows(ValidationException.class, () -> service.read(runId, caseId, evaluationId, "stdout", -1));
    }
}
