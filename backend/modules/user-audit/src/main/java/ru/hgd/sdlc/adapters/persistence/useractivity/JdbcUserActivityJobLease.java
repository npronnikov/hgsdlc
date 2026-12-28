package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Аренда в таблице {@code audit.user_activity_job_lease}: одна строка на работу, переносится одним
 * оператором {@code UPDATE … WHERE lease_until < now}. Работает одинаково на PostgreSQL и H2:
 * условие проверяется по строке, которую держит другая транзакция, только после её коммита.
 * <p>
 * Время берётся у базы, а не у часов экземпляра: расхождение часов узлов не даёт двум экземплярам
 * держать одну аренду. Держатель — имя узла и случайный идентификатор процесса: продлить и отдать
 * аренду может только тот, кто её взял, и после обновления держитель перечитывается — тогда
 * экземпляр, чью просроченную аренду уже взял другой, об этом узнаёт.
 */
public class JdbcUserActivityJobLease implements UserActivityJobLease {

    private static final String ACQUIRE_SQL = "UPDATE audit.user_activity_job_lease SET holder = ?, lease_until = ? "
            + "WHERE job = ? AND lease_until < ?";
    private static final String RENEW_SQL = "UPDATE audit.user_activity_job_lease SET lease_until = ? WHERE job = ? AND holder = ?";
    private static final String RELEASE_SQL = "UPDATE audit.user_activity_job_lease SET lease_until = ? WHERE job = ? AND holder = ?";
    private static final String HOLDER_SQL = "SELECT holder FROM audit.user_activity_job_lease WHERE job = ?";
    private static final String NOW_SQL = "SELECT CURRENT_TIMESTAMP";

    private final JdbcTemplate jdbc;
    private final String holder;

    public JdbcUserActivityJobLease(JdbcTemplate jdbc, String sourceNode) {
        this.jdbc = jdbc;
        String node = sourceNode == null || sourceNode.isBlank() ? "node" : sourceNode.strip();
        this.holder = node.substring(0, Math.min(node.length(), 80)) + "/" + UUID.randomUUID();
    }

    @Override
    public boolean acquire(String job, Duration lease) {
        Instant now = now();
        return jdbc.update(ACQUIRE_SQL, holder, Timestamp.from(now.plus(lease)), job, Timestamp.from(now)) == 1
                && heldByThisInstance(job);
    }

    @Override
    public boolean renew(String job, Duration lease) {
        return jdbc.update(RENEW_SQL, Timestamp.from(now().plus(lease)), job, holder) == 1 && heldByThisInstance(job);
    }

    @Override
    public void release(String job) {
        jdbc.update(RELEASE_SQL, Timestamp.from(now()), job, holder);
    }

    private boolean heldByThisInstance(String job) {
        return Objects.equals(holder, jdbc.queryForObject(HOLDER_SQL, String.class, job));
    }

    private Instant now() {
        return Objects.requireNonNull(jdbc.queryForObject(NOW_SQL, Timestamp.class)).toInstant();
    }
}
