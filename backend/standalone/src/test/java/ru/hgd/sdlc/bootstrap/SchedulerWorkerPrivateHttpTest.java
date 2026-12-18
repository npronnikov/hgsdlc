package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.internal.scheduler.HttpSchedulerWorkerDelivery;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerHttpProtocol;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerWorkerAdmissionAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.scheduling.JournaledScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.LocalSchedulerWorkerDelivery;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.bootstrap.scheduler.WorkerSchedulerHttpConfiguration;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;
import static ru.hgd.sdlc.adapters.internal.scheduler.SchedulerHttpProtocol.EXECUTE_PATH;
import static ru.hgd.sdlc.adapters.internal.scheduler.SchedulerHttpProtocol.WAKE_PATH;

class SchedulerWorkerPrivateHttpTest {
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private final Identity identity = new Identity("worker-1", UUID.randomUUID());
    private final SchedulerTarget target = SchedulerTarget.worker(identity.workerId(), identity.incarnationId());
    private final WorkerRegistrationSession session = mock(WorkerRegistrationSession.class);
    private final WorkerRegistryRepository registry = mock(WorkerRegistryRepository.class);
    private final OwnedRunDispatcher dispatcher = mock(OwnedRunDispatcher.class);
    private final AtomicInteger calls = new AtomicInteger();
    private final CountDownLatch release = new CountDownLatch(1);
    private JdbcSchedulerInvocationJournal journal;
    private DataSourceTransactionManager transactions;
    private SchedulerInvocationExecutor executor;
    private WorkerSchedulerReceiver receiver;

    @BeforeEach
    void prepare() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:scheduler-http-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        new JdbcTemplate(ds).execute("CREATE TABLE run_workers (schedule_leader boolean)");
        new ResourceDatabasePopulator(new ClassPathResource("db/changelog/153-scheduler-journal.sql")).execute(ds);
        transactions = new DataSourceTransactionManager(ds);
        journal = new JdbcSchedulerInvocationJournal(new JdbcTemplate(ds), transactions, new SchedulerWorkerAdmissionAdapter(registry));
        when(registry.lockReadyIncarnations(Set.of(identity))).thenReturn(true);
        when(session.identity()).thenReturn(identity);
        when(session.acceptsWork()).thenReturn(true);
        route(URI.create("http://127.0.0.1:8080"), State.READY);
        var handler = new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.PR_QUEUE; }
            @Override public SchedulerJobResult execute(Context context) {
                calls.incrementAndGet();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test scan did not finish");
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(stopped);
                }
                return SchedulerJobResult.succeeded(SchedulerJobResult.Summary.EMPTY);
            }
        };
        executor = new SchedulerInvocationExecutor(journal, List.of(handler), Duration.ofSeconds(2),
                Duration.ofMillis(200), 1);
        receiver = new WorkerSchedulerReceiver(session, registry, new RunActivityRegistry(), dispatcher, journal, executor);
    }

    @AfterEach void close() {
        release.countDown();
        executor.close();
    }

    @Test
    void privatePortAcceptsOnlyTheSignedInvocationAndNeverExposesItOnThePublicPort() throws Exception {
        int privatePort;
        try (var socket = new ServerSocket(0)) {
            privatePort = socket.getLocalPort();
        }
        try (var context = new SpringApplicationBuilder(HttpFixture.class)
                .initializers(app -> app.getBeanFactory().registerSingleton("workerSchedulerReceiver", receiver))
                .run("--server.port=0", "--server.address=127.0.0.1",
                        "--spring.config.location=optional:classpath:/scheduler-test-isolated.yml",
                        "--hgsdlc.application.role=worker", "--hgsdlc.scheduler.enabled=true",
                        "--hgsdlc.scheduler.internal-port=" + privatePort, "--hgsdlc.scheduler.transport-key=" + KEY,
                        "--spring.main.banner-mode=off")) {
            int mainPort = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
            route(URI.create("http://127.0.0.1:" + mainPort), State.READY);
            var protocol = new SchedulerHttpProtocol(KEY);
            var http = HttpClient.newHttpClient();
            var task = task();
            String path = EXECUTE_PATH.replace("{invocationId}", task.invocationId().toString());
            URI privateUri = uri(privatePort, path);

            assertThat(send(http, HttpRequest.newBuilder(privateUri).POST(HttpRequest.BodyPublishers.noBody()).build()))
                    .isEqualTo(403);
            var badKey = new byte[32];
            badKey[0] = 1;
            var outsider = new SchedulerHttpProtocol(Base64.getEncoder().encodeToString(badKey));
            assertThat(send(http, outsider.request(privateUri, "POST", task.invocationId(), target)
                    .POST(HttpRequest.BodyPublishers.noBody()).build())).isEqualTo(403);
            assertThat(send(http, protocol.request(uri(mainPort, path), "POST", task.invocationId(), target)
                    .header("Authorization", "Bearer user-session").POST(HttpRequest.BodyPublishers.noBody()).build()))
                    .isEqualTo(403);
            assertThat(send(http, HttpRequest.newBuilder(uri(privatePort, "/actuator/health")).GET().build()))
                    .isEqualTo(403);
            assertThat(journal.find(task.invocationId()).orElseThrow().state()).isEqualTo(SchedulerExecutionState.PENDING);

            var delivery = new HttpSchedulerWorkerDelivery(new WorkerRouteDirectory(registry), protocol, privatePort);
            assertThat(delivery.readyIncarnation(identity.workerId())).contains(identity.incarnationId());
            assertThat(delivery.execute(task, target).httpStatus()).isEqualTo(202);
            assertThat(delivery.execute(task, target).httpStatus()).isEqualTo(202);
            assertThat(delivery.status(task.invocationId(), target).httpStatus()).isEqualTo(202);
            await().untilAsserted(() -> assertThat(calls).hasValue(1));
            assertThat(delivery.execute(task(), target).httpStatus()).isEqualTo(429);

            UUID unknown = UUID.randomUUID();
            assertThat(send(http, protocol.request(uri(privatePort, EXECUTE_PATH.replace("{invocationId}", unknown.toString())),
                    "POST", unknown, target).POST(HttpRequest.BodyPublishers.noBody()).build())).isEqualTo(404);
            var stale = SchedulerTarget.worker(identity.workerId(), UUID.randomUUID());
            assertThat(send(http, protocol.request(privateUri, "POST", task.invocationId(), stale)
                    .POST(HttpRequest.BodyPublishers.noBody()).build())).isEqualTo(409);

            release.countDown();
            await().untilAsserted(() -> assertThat(delivery.status(task.invocationId(), target).httpStatus()).isEqualTo(200));
            assertThat(delivery.execute(task, target).httpStatus()).isEqualTo(200);
            assertThat(calls).hasValue(1);

            var calendar = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, Instant.now());
            journal.createOrRead(calendar);
            var run = UUID.randomUUID();
            when(dispatcher.wake(identity, run)).thenReturn(true);
            URI wake = uri(privatePort, WAKE_PATH.replace("{runId}", run.toString()));
            assertThat(send(http, protocol.request(wake, "POST", calendar.invocationId(), target)
                    .POST(HttpRequest.BodyPublishers.noBody()).build())).isEqualTo(409);
            journal.beginDelivery(calendar.invocationId(), SchedulerDeliveryAttempt.Action.WAKE, target, run);
            assertThat(delivery.wake(calendar.invocationId(), run, target).outcome())
                    .isEqualTo(SchedulerDeliveryAttempt.Outcome.ACCEPTED);
            verify(dispatcher).wake(identity, run);
        }
    }

    @Test
    void expiredLeaseCanBeAcceptedAgainButPreviousGenerationCannotMutate() {
        var task = task();
        var previous = journal.claim(task.invocationId(), target, Duration.ofMillis(50)).lease();
        await().atMost(Duration.ofSeconds(2)).until(() -> !journal.heartbeat(previous, Duration.ofMillis(1)));
        assertThat(receiver.execute(task.invocationId(), target).httpStatus()).isEqualTo(202);
        assertThatThrownBy(() -> journal.inFence(previous, () -> null)).isInstanceOf(SchedulerLeaseLostException.class);
        release.countDown();
        await().untilAsserted(() -> assertThat(receiver.status(task.invocationId(), target).httpStatus()).isEqualTo(200));
        assertThat(journal.find(task.invocationId()).orElseThrow().attemptGeneration()).isEqualTo(2);
        assertThat(calls).hasValue(1);
    }

    @Test
    void nonReadyAndReplacedWorkerCannotAcceptBusinessInvocation() {
        var task = task();
        when(session.acceptsWork()).thenReturn(false);
        assertThat(receiver.execute(task.invocationId(), target).httpStatus()).isEqualTo(503);
        when(session.acceptsWork()).thenReturn(true);
        route(URI.create("http://127.0.0.1:8080"), State.DRAINING);
        assertThat(receiver.execute(task.invocationId(), target).httpStatus()).isEqualTo(503);
        var replacement = new Identity(identity.workerId(), UUID.randomUUID());
        when(registry.findByWorkerId(identity.workerId())).thenReturn(Optional.of(new Entry(
                new Registration(replacement, URI.create("http://127.0.0.1:8080"), "/tmp/w", "default", 1),
                State.READY, Instant.now(), 0, false, "{}")));
        assertThat(receiver.status(task.invocationId(), target).httpStatus()).isEqualTo(409);
        assertThat(receiver.execute(task.invocationId(), target).httpStatus()).isEqualTo(409);
        assertThat(calls).hasValue(0);
    }

    @Test
    void calendarWakeIsJournaledOnlyAfterCommitAndUsesTheCurrentOwnerWithoutUserCredentials() {
        var calendar = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, Instant.now());
        journal.createOrRead(calendar);
        var lease = journal.claim(calendar.invocationId(), SchedulerTarget.global(), Duration.ofSeconds(10)).lease();
        UUID run = UUID.randomUUID();
        var queue = mock(RunWorkerQueueRepository.class);
        when(queue.findOwner(run)).thenReturn(Optional.of(identity.workerId()));
        when(dispatcher.wake(identity, run)).thenReturn(true);
        var transport = new LocalSchedulerWorkerDelivery(() -> receiver, transactions);
        var wake = new JournaledScheduledRunWake(queue, transport, transport, journal, transactions);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            wake.wakeAfterCommit(calendar.invocationId(), run);
            status.setRollbackOnly();
        });
        verifyNoInteractions(dispatcher);
        assertThat(journal.countDeliveries(calendar.invocationId(), SchedulerDeliveryAttempt.Action.WAKE)).isZero();
        journal.inFence(lease, () -> {
            wake.wakeAfterCommit(calendar.invocationId(), run);
            assertThat(journal.countDeliveries(calendar.invocationId(), SchedulerDeliveryAttempt.Action.WAKE)).isZero();
            return null;
        });
        verify(dispatcher).wake(identity, run);
        assertThat(journal.countDeliveries(calendar.invocationId(), SchedulerDeliveryAttempt.Action.WAKE)).isEqualTo(1);
        assertThat(journal.hasPendingWake(calendar.invocationId(), run, target)).isFalse();
    }

    private SchedulerTaskData task() {
        var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, identity.workerId(), Instant.now());
        journal.createOrRead(task);
        journal.bindTarget(task.invocationId(), target);
        return task;
    }

    private void route(URI endpoint, State state) {
        when(registry.findByWorkerId(identity.workerId())).thenReturn(Optional.of(new Entry(
                new Registration(identity, endpoint, "/tmp/w", "default", 1), state, Instant.now(), 0, false, "{}")));
        when(registry.findRoutes()).thenReturn(List.of(new Route(identity, endpoint, state)));
    }

    private static URI uri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static int send(HttpClient client, HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
    @Import(WorkerSchedulerHttpConfiguration.class)
    static class HttpFixture {}
}
