package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityJobLease;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Аренда фоновой работы журнала на настоящей схеме (H2, Liquibase): одну работу за раз ведёт один
 * экземпляр; упавший экземпляр отдаёт аренду не дольше чем за срок; прежний держатель узнаёт,
 * что аренду взяли без него.
 */
class JournalJobLeaseIntegrationTest {

    private static final Duration LEASE = Duration.ofSeconds(600);

    private JournalStores.Fresh base;
    private UserActivityJobLease first;
    private UserActivityJobLease second;

    @BeforeEach
    void setUp() throws Exception {
        base = JournalStores.freshH2();
        first = new JdbcUserActivityJobLease(base.jdbc(), "node-a");
        second = new JdbcUserActivityJobLease(base.jdbc(), "node-b");
    }

    @AfterEach
    void tearDown() {
        base.close();
    }

    @Test
    void oneInstanceHoldsTheJobWhileAnotherIsSkipped() {
        assertThat(first.acquire(UserActivityJobLease.CLEANUP, LEASE)).isTrue();

        assertThat(second.acquire(UserActivityJobLease.CLEANUP, LEASE)).isFalse();
        assertThat(first.renew(UserActivityJobLease.CLEANUP, LEASE)).isTrue();
    }

    @Test
    void jobsAreLeasedSeparately() {
        base.jdbc().update("INSERT INTO audit.user_activity_job_lease (job, lease_until) VALUES ('another', CURRENT_TIMESTAMP)");
        assertThat(first.acquire(UserActivityJobLease.CLEANUP, LEASE)).isTrue();

        assertThat(second.acquire("another", LEASE)).isTrue();
    }

    @Test
    void releaseHandsTheJobToTheNextInstanceWithoutWaitingForTheTerm() {
        assertThat(first.acquire(UserActivityJobLease.CLEANUP, LEASE)).isTrue();

        first.release(UserActivityJobLease.CLEANUP);

        assertThat(second.acquire(UserActivityJobLease.CLEANUP, LEASE)).isTrue();
    }

    // экземпляр остановился, не отдав аренду: по истечении срока работу продолжает другой,
    // а вернувшийся прежний держатель продлить её уже не может
    @Test
    void expiredLeaseIsTakenOverAndTheFormerHolderCannotRenew() {
        assertThat(first.acquire(UserActivityJobLease.CLEANUP, LEASE)).isTrue();
        base.jdbc().update("UPDATE audit.user_activity_job_lease SET lease_until = CURRENT_TIMESTAMP - INTERVAL '1' SECOND WHERE job = ?",
                UserActivityJobLease.CLEANUP);

        assertThat(second.acquire(UserActivityJobLease.CLEANUP, LEASE)).isTrue();
        assertThat(first.renew(UserActivityJobLease.CLEANUP, LEASE)).isFalse();
        assertThat(second.renew(UserActivityJobLease.CLEANUP, LEASE)).isTrue();
    }

    @Test
    void releaseByANonHolderLeavesTheLeaseWhereItIs() {
        assertThat(first.acquire(UserActivityJobLease.CLEANUP, LEASE)).isTrue();

        second.release(UserActivityJobLease.CLEANUP);

        assertThat(second.acquire(UserActivityJobLease.CLEANUP, LEASE)).isFalse();
        assertThat(first.renew(UserActivityJobLease.CLEANUP, LEASE)).isTrue();
    }
}
