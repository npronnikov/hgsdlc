package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport.Problem;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityIntegrityPort;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Цепочка строк журнала в базе. Голова цепочки — одна строка таблицы; адаптер записи берёт её
 * под блокировку в той же транзакции, что и вставка, поэтому экземпляры пишут по очереди и
 * цепочка не раздваивается. Работает одинаково на PostgreSQL и H2: блокировка строки держится
 * до конца транзакции и читающий после неё видит уже обновлённое значение.
 * <p>
 * Очистка журнала удаляет строки из середины цепочки: у каждой удалённой строки остаётся отметка
 * с её хешами — с ней цепочка через освобождившееся место по-прежнему сходится. Отметки старше
 * первой живой строки больше никем не читаются и убираются, кроме одной, на которую эта строка
 * ссылается. Без ключа отметку, как и хеш, сможет подделать всякий, у кого есть запись в базу.
 * <p>
 * Голова цепочки подписана тем же ключом, что и строки: подпись связывает хеш последнего элемента,
 * его номер и границу последней успешной проверки. Переписать голову — усечь хвост и назвать
 * последней строку повыше — без ключа нельзя, а даже правильно подписанная голова, за которой
 * цепочка стала короче, чем на прошлой проверке, — нарушение {@code truncated}.
 * <p>
 * Голова подписана тем же ключом, что и строки: подпись связывает хеш последнего элемента, его
 * номер и границу последней успешной проверки. Переписать голову — усечь хвост и назвать последней
 * строку повыше — без ключа нельзя, а цепочка, конец которой оказался раньше той границы, —
 * нарушение {@code truncated}. Строка без хеша после начала цепочки — {@code unhashed}: адаптер
 * записи пишет только строки с хешем. При заданном ключе строка или отметка, хешированная без
 * ключа, выше первого подписанного ключом элемента — {@code unkeyed}: так обходят ключ.
 * <p>
 * Проверка идёт по строкам и отметкам в порядке номеров в одной транзакции чтения: сначала
 * открывается курсор строк, затем — курсор отметок, поэтому параллельная очистка не выглядит
 * нарушением (строка, прочитанная живой, а её отметка — появившейся, остаётся строкой).
 */
public class JdbcUserActivityChain implements UserActivityIntegrityPort {

    static final String LOCK_HEAD_SQL = "SELECT last_hash, last_seq, verified_seq, head_hash "
            + "FROM user_activity_chain_head WHERE id = 1 FOR UPDATE";
    static final String HEAD_SQL = "SELECT last_hash, last_seq, verified_seq, head_hash FROM user_activity_chain_head WHERE id = 1";
    static final String MOVE_HEAD_SQL = "UPDATE user_activity_chain_head SET last_hash = ?, last_seq = ?, head_hash = ?, updated_at = ? WHERE id = 1";
    private static final String VERIFIED_SEQ_SQL = "SELECT verified_seq FROM user_activity_chain_head WHERE id = 1";
    private static final String REMEMBER_SQL = "UPDATE user_activity_chain_head SET verified_seq = ?, head_hash = ? WHERE id = 1";
    /** Строки с хешем за головой: их не писал адаптер записи — он двигает голову в той же транзакции. */
    private static final String BEYOND_HEAD_SQL = "SELECT count(*) FROM user_activity_events WHERE row_hash IS NOT NULL "
            + "AND seq > (SELECT last_seq FROM user_activity_chain_head WHERE id = 1)";
    static final String INSERT_MARK_SQL = "INSERT INTO user_activity_chain_gaps (seq, prev_hash, row_hash, mark_hash, created_at) "
            + "VALUES (?, ?, ?, ?, ?)";
    private static final String NEXT_SEQ_SQL = "SELECT nextval('user_activity_event_seq') FROM (VALUES %s) t(x)";
    private static final String EXISTING_IDS_SQL = "SELECT id FROM user_activity_events WHERE id IN (%s)";
    private static final String FIRST_LIVE_SEQ_SQL = "SELECT min(seq) FROM user_activity_events WHERE row_hash IS NOT NULL";
    private static final String UNCHAINED_ROWS_SQL = "SELECT count(*) FROM user_activity_events WHERE row_hash IS NULL";
    private static final String FIRST_MARK_SEQ_SQL = "SELECT min(seq) FROM user_activity_chain_gaps";
    /** Строки без хеша после начала цепочки: адаптер записи пишет только строки с хешем. */
    private static final String UNHASHED_SEQS_SQL = "SELECT seq FROM user_activity_events WHERE row_hash IS NULL "
            + "AND seq > ? ORDER BY seq";
    /** Первый элемент, подписанный ключом: выше него строка без ключа — обход ключа. Читается по индексу до первого совпадения. */
    private static final String FIRST_KEYED_ROW_SQL = "SELECT seq FROM user_activity_events WHERE row_hash LIKE ? "
            + "ORDER BY seq LIMIT 1";
    private static final String FIRST_KEYED_MARK_SQL = "SELECT seq FROM user_activity_chain_gaps WHERE mark_hash LIKE ? "
            + "ORDER BY seq LIMIT 1";
    private static final String ELEMENT_ROW_SQL = "SELECT count(*) FROM user_activity_events WHERE seq = ? AND row_hash IS NOT NULL";
    private static final String ELEMENT_MARK_SQL = "SELECT count(*) FROM user_activity_chain_gaps WHERE seq = ?";
    /** Первая строка цепочки без предшественника: у законной цепочки она одна и в самом начале. */
    private static final String CHAIN_START_ROW_SQL = "SELECT min(seq) FROM user_activity_events "
            + "WHERE prev_hash IS NULL AND row_hash IS NOT NULL";
    /** Отметки ниже первой живой строки никем не читаются; остаётся та, на которую ссылается эта строка. */
    private static final String PRUNE_MARKS_SQL = "DELETE FROM user_activity_chain_gaps "
            + "WHERE seq < ? AND seq <> (SELECT max(seq) FROM user_activity_chain_gaps WHERE seq < ?)";
    private static final String ROWS_SQL = "SELECT " + String.join(", ", UserActivityRowCells.READ_COLUMNS)
            + ", prev_hash, row_hash FROM user_activity_events WHERE row_hash IS NOT NULL ORDER BY seq";
    private static final String MARKS_SQL = "SELECT seq, prev_hash, row_hash, mark_hash FROM user_activity_chain_gaps ORDER BY seq";
    private static final int FETCH_SIZE = 1_000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TransactionTemplate reading;
    private final UserActivityRowHash hasher;

    public JdbcUserActivityChain(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
                                 UserActivityRowHash hasher) {
        this.jdbc = jdbcTemplate;
        this.hasher = hasher;
        this.transaction = new TransactionTemplate(transactionManager);
        this.reading = new TransactionTemplate(transactionManager);
        this.reading.setReadOnly(true);
    }

    /**
     * Блокирует голову цепочки до конца транзакции вызывающего. Вызывается только внутри
     * транзакции записи, удаления или запоминания проверки: вне её блокировка снимается сразу.
     */
    public ChainHead lockHead() {
        return transaction.execute(status -> jdbc.queryForObject(LOCK_HEAD_SQL, (row, index) -> head(row)));
    }

    /** Переводит голову на только что записанную строку и подписывает её тем же способом, что и строки. */
    public void moveHead(String rowHash, long seq) {
        // блокировка головы ещё у транзакции вызывающего: границу проверки читаем без гонки с проверкой
        Long verifiedSeq = jdbc.queryForObject(VERIFIED_SEQ_SQL, Long.class);
        jdbc.update(MOVE_HEAD_SQL, rowHash, seq, hasher.head(rowHash, seq, verifiedSeq), OffsetDateTime.now(ZoneOffset.UTC));
    }

    /** Хеш строки и отметки — тем способом, который задан настройкой. */
    public UserActivityRowHash hasher() {
        return hasher;
    }

    /** Номера для строк батча — по одному вызову sequence на строку, как при вставке с умолчанием. */
    public List<Long> nextSeqs(int count) {
        String rows = String.join(",", Collections.nCopies(count, "(0)"));
        List<Long> seqs = new ArrayList<>(jdbc.queryForList(NEXT_SEQ_SQL.formatted(rows), Long.class));
        Collections.sort(seqs);
        return seqs;
    }

    /** Идентификаторы из списка, которые уже лежат в таблице: повторная доставка не входит в цепочку второй раз. */
    public Set<UUID> existingIds(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        return new HashSet<>(jdbc.queryForList(EXISTING_IDS_SQL.formatted(marks), UUID.class, ids.toArray()));
    }

    /**
     * Оставляет отметки удалённых строк цепочки. Вызывается в одной транзакции с удалением,
     * под блокировкой головы: иначе между удалением и отметкой цепочка на миг выглядит разорванной.
     */
    public void markDeleted(List<UserActivityEventEntity> deleted) {
        List<UserActivityEventEntity> chained = deleted.stream().filter(row -> row.getRowHash() != null).toList();
        if (chained.isEmpty()) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbc.batchUpdate(INSERT_MARK_SQL, chained, chained.size(), (statement, row) -> {
            statement.setLong(1, row.getSeq());
            statement.setString(2, row.getPrevHash());
            statement.setString(3, row.getRowHash());
            statement.setString(4, hasher.mark(row.getSeq(), row.getPrevHash(), row.getRowHash()));
            statement.setObject(5, now);
        });
        Long firstLive = jdbc.queryForObject(FIRST_LIVE_SEQ_SQL, Long.class);
        long boundary = firstLive == null ? Long.MAX_VALUE : firstLive;
        jdbc.update(PRUNE_MARKS_SQL, boundary, boundary);
    }

    /**
     * Сверяет цепочку и, если она цела, запоминает в голове, где сверка закончилась: следующая
     * проверка сравнит с этим концом цепочки. Исключение означает, что хранилище недоступно.
     */
    @Override
    public UserActivityIntegrityReport verify() {
        ChainHead[] seen = new ChainHead[1];
        UserActivityIntegrityReport report = reading.execute(status -> {
            seen[0] = readHead();
            return verifyInTransaction(seen[0]);
        });
        if (report.intact() && seen[0].lastSeq() != null) {
            rememberVerified(seen[0].lastSeq());
        }
        return report;
    }

    private ChainHead readHead() {
        return jdbc.queryForObject(HEAD_SQL, (row, index) -> head(row));
    }

    private UserActivityIntegrityReport verifyInTransaction(ChainHead head) {
        Long unchained = jdbc.queryForObject(UNCHAINED_ROWS_SQL, Long.class);
        // одним оператором со чтением головы: у строки, записанной параллельно, голова уже называет её
        long beyond = head.lastSeq() == null ? 0 : jdbc.queryForObject(BEYOND_HEAD_SQL, Long.class);
        Long chainStart = chainStart();
        Unhashed unhashed = chainStart == null ? Unhashed.NONE : unhashedAbove(chainStart);
        Long firstKeyed = hasher.keyed() ? firstKeyedSeq() : null;
        // записанная за сваленной головой строка переподпишет её: сохраняются два следа усечения —
        // исчезнувший конец прошлой проверки и цепочка, начавшаяся заново позже него
        boolean verifiedEndGone = head.verifiedSeq() != null && chainStart != null && chainStart <= head.verifiedSeq()
                && !elementExists(head.verifiedSeq());
        Long restartedAt = jdbc.queryForObject(CHAIN_START_ROW_SQL, Long.class);
        DataSource dataSource = Objects.requireNonNull(jdbc.getDataSource(), "jdbc template without a data source");
        Connection connection = DataSourceUtils.getConnection(dataSource);
        PreparedStatement rowsStatement = null;
        PreparedStatement marksStatement = null;
        ResultSet rows = null;
        ResultSet marks = null;
        try {
            // порядок важен: строки читаются раньше отметок — см. комментарий класса
            rowsStatement = connection.prepareStatement(ROWS_SQL);
            rowsStatement.setFetchSize(FETCH_SIZE);
            rows = rowsStatement.executeQuery();
            marksStatement = connection.prepareStatement(MARKS_SQL);
            marksStatement.setFetchSize(FETCH_SIZE);
            marks = marksStatement.executeQuery();
            return walk(head, unchained == null ? 0 : unchained, beyond, unhashed, firstKeyed, verifiedEndGone,
                    restartedAt, rows, marks);
        } catch (SQLException ex) {
            throw new IllegalStateException("User activity chain cannot be read: " + firstLine(ex.getMessage()), ex);
        } finally {
            close(rows, marks, rowsStatement, marksStatement);
        }
    }

    /** Номер первого элемента цепочки — строки или отметки: null, пока цепочка не началась. */
    private Long chainStart() {
        Long firstRow = jdbc.queryForObject(FIRST_LIVE_SEQ_SQL, Long.class);
        Long firstMark = jdbc.queryForObject(FIRST_MARK_SEQ_SQL, Long.class);
        if (firstRow == null) {
            return firstMark;
        }
        return firstMark == null || firstRow <= firstMark ? firstRow : firstMark;
    }

    /** Строки без хеша после начала цепочки: сколько их и первые номера — для отчёта. */
    private Unhashed unhashedAbove(long chainStart) {
        return jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement(UNHASHED_SEQS_SQL);
            statement.setFetchSize(FETCH_SIZE);
            statement.setLong(1, chainStart);
            return statement;
        }, (ResultSetExtractor<Unhashed>) rows -> {
            long count = 0;
            List<Long> seqs = new ArrayList<>();
            while (rows.next()) {
                if (seqs.size() < UserActivityIntegrityReport.PROBLEM_LIMIT) {
                    seqs.add(rows.getLong(1));
                }
                count++;
            }
            return new Unhashed(count, seqs);
        });
    }

    /** Элемент цепочки с этим номером — строка или отметка — ещё на месте. */
    private boolean elementExists(long seq) {
        Long row = jdbc.queryForObject(ELEMENT_ROW_SQL, Long.class, seq);
        Long mark = jdbc.queryForObject(ELEMENT_MARK_SQL, Long.class, seq);
        return row + mark > 0;
    }

    /** Первая строка или отметка, подписанная ключом: null, пока их нет. */
    private Long firstKeyedSeq() {
        String keyed = UserActivityRowHash.KEYED + "%";
        Long firstRow = jdbc.queryForList(FIRST_KEYED_ROW_SQL, Long.class, keyed).stream().findFirst().orElse(null);
        Long firstMark = jdbc.queryForList(FIRST_KEYED_MARK_SQL, Long.class, keyed).stream().findFirst().orElse(null);
        if (firstRow == null) {
            return firstMark;
        }
        return firstMark == null || firstRow <= firstMark ? firstRow : firstMark;
    }

    /** Конец сверенной цепочки — в голове, под её подписью. */
    private void rememberVerified(long verifiedSeq) {
        transaction.executeWithoutResult(status -> {
            ChainHead head = lockHead();
            if (head.verifiedSeq() != null && head.verifiedSeq() >= verifiedSeq) {
                return;
            }
            // голова могла уйти вперёд, пока шла сверка: подписывается её текущее состояние
            jdbc.update(REMEMBER_SQL, verifiedSeq, hasher.head(head.lastHash(), head.lastSeq(), verifiedSeq));
        });
    }

    private static ChainHead head(ResultSet row) throws SQLException {
        return new ChainHead(row.getString("last_hash"), row.getObject("last_seq", Long.class),
                row.getObject("verified_seq", Long.class), row.getString("head_hash"));
    }

    private UserActivityIntegrityReport walk(ChainHead head, long unchained, long beyond, Unhashed unhashed,
                                             Long firstKeyed, boolean verifiedEndGone, Long restartedAt,
                                             ResultSet rows, ResultSet marks) throws SQLException {
        List<Problem> problems = new ArrayList<>();
        long problemCount = headProblems(head, firstKeyed, problems);
        long verifiedRows = 0;
        long removedRows = 0;
        Long fromSeq = null;
        Long untilSeq = null;
        Long previousSeq = null;
        String expectedPrev = null;
        boolean reachedHead = head.lastHash() == null;
        Element row = nextRow(rows);
        Element mark = nextMark(marks);
        while (row != null || mark != null) {
            boolean live = row != null && (mark == null || row.seq() <= mark.seq());
            Element element = live ? row : mark;
            if (live) {
                if (fromSeq == null) {
                    fromSeq = element.seq();
                }
                untilSeq = element.seq();
                verifiedRows++;
            } else {
                removedRows++;
            }
            // у первой отметки цепочки предшественника нет: старые отметки убраны очисткой
            boolean first = previousSeq == null && !live;
            if (!first && !Objects.equals(element.prevHash(), expectedPrev)) {
                problemCount++;
                problem(problems, element.seq(), "link", previousSeq == null
                        ? "the chain does not start here: the row refers to an earlier element"
                        : "does not follow seq " + previousSeq);
            }
            if (live) {
                // раскладка хеша — по версии схемы самой строки: колонка, добавленная позже, её не меняет
                int schemaVersion = UserActivityRowCells.schemaVersion(element.texts());
                if (unkeyed(element.rowHash(), element.seq(), firstKeyed)) {
                    problemCount++;
                    problem(problems, element.seq(), "unkeyed",
                            "the row is hashed without the key above the first element signed with the key");
                } else if (hasher.verifiesRow(schemaVersion, element.texts(), element.prevHash(), element.rowHash())) {
                    // содержимое строки сходится с её хешем
                } else if (hasher.unknownKey(element.rowHash())) {
                    // ключа, которым записана строка, нет среди ключей проверки
                    problemCount++;
                    problem(problems, element.seq(), "unverifiable",
                            "the row was written with a key that is not configured");
                } else {
                    problemCount++;
                    problem(problems, element.seq(), "modified", "the row content does not match its hash");
                }
            } else if (unkeyed(element.markHash(), element.seq(), firstKeyed)) {
                problemCount++;
                problem(problems, element.seq(), "unkeyed",
                        "the mark of the removed row is hashed without the key above the first element signed with the key");
            } else if (!hasher.verifiesMark(element.seq(), element.prevHash(), element.rowHash(), element.markHash())) {
                problemCount++;
                problem(problems, element.seq(), "marker",
                        "the mark of the removed row does not match its hashes");
            }
            expectedPrev = element.rowHash();
            previousSeq = element.seq();
            if (head.lastHash() != null && head.lastHash().equals(element.rowHash())) {
                reachedHead = true;
                break;
            }
            if (live) {
                row = nextRow(rows);
                // строка прочитана живой до коммита параллельной очистки, а её отметка — после: остаётся строкой
                if (mark != null && mark.seq() == element.seq()) {
                    mark = nextMark(marks);
                }
            } else {
                mark = nextMark(marks);
            }
        }
        if (!reachedHead || (head.lastHash() == null && previousSeq != null)) {
            problemCount++;
            problem(problems, previousSeq == null ? 0 : previousSeq, "head", head.lastHash() == null
                    ? "the chain head is empty while the journal has chained rows"
                    : "the chain does not end at the row named by the chain head: rows are missing at the end");
        }
        if (head.verifiedSeq() != null) {
            if (previousSeq == null || previousSeq < head.verifiedSeq()) {
                problemCount++;
                problem(problems, previousSeq == null ? 0 : previousSeq, "truncated", previousSeq == null
                        ? "not a single element of the chain is left while the last successful verification ended at seq "
                                + head.verifiedSeq()
                        : "the chain ends at seq " + previousSeq + " while the last successful verification ended at seq "
                                + head.verifiedSeq() + ": the newest rows are missing");
            } else if (verifiedEndGone) {
                problemCount++;
                problem(problems, head.verifiedSeq(), "truncated", "seq " + head.verifiedSeq() + ", the end of the last "
                        + "successful verification, is gone without a mark: rows were removed outside the cleanup");
            } else if (restartedAt != null && restartedAt > head.verifiedSeq()) {
                problemCount++;
                problem(problems, restartedAt, "truncated", "the chain starts at seq " + restartedAt + " while the last "
                        + "successful verification ended at seq " + head.verifiedSeq() + ": everything before is gone");
            }
        }
        if (beyond > 0) {
            problemCount++;
            problem(problems, head.lastSeq(), "head",
                    beyond + " rows lie beyond the chain head: they were not chained by the journal writer");
        }
        for (Long seq : unhashed.seqs()) {
            problem(problems, seq, "unhashed",
                    "the row has no hash after the chain had started: it was not written by the journal writer");
        }
        problemCount += unhashed.count();
        return new UserActivityIntegrityReport(true, hasher.algorithm(), problemCount == 0, verifiedRows, fromSeq, untilSeq,
                removedRows, unchained, problemCount, problems, Instant.now(), head.headHash());
    }

    /** Подпись головы: не сходится — нарушение {@code head}, чужим ключом — {@code unverifiable}, без ключа — {@code unkeyed}. */
    private long headProblems(ChainHead head, Long firstKeyed, List<Problem> problems) {
        if (head.untouched()
                || hasher.verifiesHead(head.lastHash(), head.lastSeq(), head.verifiedSeq(), head.headHash())) {
            return 0;
        }
        long at = head.lastSeq() == null ? 0 : head.lastSeq();
        if (hasher.unknownKey(head.headHash())) {
            problem(problems, at, "unverifiable", "the chain head is signed with a key that is not configured");
        } else if (unkeyed(head.headHash(), Long.MAX_VALUE, firstKeyed)) {
            problem(problems, at, "unkeyed", "the chain head is hashed without the key while the chain is keyed");
        } else {
            problem(problems, at, "head", "the chain head is not confirmed by its signature: it was rewritten without the key"
                    + " or written before the head was signed");
        }
        return 1;
    }

    /** Элемент выше первого подписанного ключом хеширован без ключа: при заданном ключе так пишут только в обход ключа. */
    private boolean unkeyed(String hash, long seq, Long firstKeyed) {
        return hasher.keyed() && firstKeyed != null && seq > firstKeyed && UserActivityRowHash.plain(hash);
    }

    private static void problem(List<Problem> problems, long seq, String kind, String detail) {
        if (problems.size() < UserActivityIntegrityReport.PROBLEM_LIMIT) {
            problems.add(new Problem(seq, kind, detail));
        }
    }

    private static Element nextRow(ResultSet rows) throws SQLException {
        return rows.next() ? new Element(rows.getLong("seq"), rows.getString("prev_hash"), rows.getString("row_hash"), null,
                UserActivityRowCells.texts(rows)) : null;
    }

    private static Element nextMark(ResultSet marks) throws SQLException {
        return marks.next() ? new Element(marks.getLong("seq"), marks.getString("prev_hash"), marks.getString("row_hash"),
                marks.getString("mark_hash"), null) : null;
    }

    private static void close(ResultSet rows, ResultSet marks, PreparedStatement rowsStatement, PreparedStatement marksStatement) {
        close(rows);
        close(marks);
        close(rowsStatement);
        close(marksStatement);
    }

    private static void close(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) {
                // чтение уже закончено
            }
        }
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int lineEnd = message.indexOf('\n');
        return lineEnd < 0 ? message : message.substring(0, lineEnd);
    }

    /**
     * Голова цепочки: хеш и номер последнего элемента, граница последней успешной проверки
     * и подпись всего этого тем же способом, каким подписаны строки.
     */
    public record ChainHead(String lastHash, Long lastSeq, Long verifiedSeq, String headHash) {
        /** Голова, которой ещё не двигали: пустая и без подписи. */
        boolean untouched() {
            return lastHash == null && lastSeq == null && verifiedSeq == null && headHash == null;
        }
    }

    /** Строки без хеша после начала цепочки: сколько их и первые номера. */
    private record Unhashed(long count, List<Long> seqs) {
        static final Unhashed NONE = new Unhashed(0, List.of());
    }

    /** Элемент цепочки в порядке номеров: живая строка или отметка удалённой. */
    private record Element(long seq, String prevHash, String rowHash, String markHash, List<String> texts) {
    }
}
